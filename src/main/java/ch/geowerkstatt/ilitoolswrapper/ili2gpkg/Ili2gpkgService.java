package ch.geowerkstatt.ilitoolswrapper.ili2gpkg;

import ch.geowerkstatt.ilitoolswrapper.IlitoolsWrapperServer;
import ch.geowerkstatt.ilitoolswrapper.files.FileManager;
import ch.geowerkstatt.ilitoolswrapper.files.ProcessingFile;
import ch.geowerkstatt.ilitoolswrapper.files.ProcessingFileSet;
import ch.geowerkstatt.ilitoolswrapper.healthcheck.ServiceHealthCheck;
import ch.geowerkstatt.ilitoolswrapper.modeldir.ModelDirValidator;
import ch.geowerkstatt.ilitoolswrapper.modeldir.PrivateNetworkPolicy;
import ch.geowerkstatt.ilitoolswrapper.modeldir.RepositoryArchiveExtractor;
import ch.geowerkstatt.ilitoolswrapper.plugins.PluginCatalog;
import ch.geowerkstatt.ilitoolswrapper.proto.ili2gpkg.ConvertRequest;
import ch.geowerkstatt.ilitoolswrapper.proto.ili2gpkg.ConvertRequestInfo;
import ch.geowerkstatt.ilitoolswrapper.proto.ili2gpkg.ConvertResponse;
import ch.geowerkstatt.ilitoolswrapper.proto.ili2gpkg.TransferFormat;
import ch.geowerkstatt.ilitoolswrapper.proto.ili2gpkg.Ili2gpkgFileStart;
import ch.geowerkstatt.ilitoolswrapper.proto.ili2gpkg.Ili2gpkgFileType;
import ch.geowerkstatt.ilitoolswrapper.proto.ili2gpkg.Ili2gpkgServiceGrpc;
import ch.geowerkstatt.ilitoolswrapper.proto.common.StatusUpdate;
import ch.geowerkstatt.ilitoolswrapper.runner.IlitoolsRunner;
import ch.geowerkstatt.ilitoolswrapper.runner.IlitoolsRunner.Timeout;
import com.google.protobuf.ByteString;
import io.grpc.Status;
import io.grpc.health.v1.HealthCheckResponse;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

public final class Ili2gpkgService extends Ili2gpkgServiceGrpc.Ili2gpkgServiceImplBase implements ServiceHealthCheck {
    // Setting --modeldir replaces the tool default entirely, so %ILI_FROM_DB has to stay available for
    // operations that read the model from the GeoPackage itself.
    private static final Set<String> MODEL_DIR_PLACEHOLDERS = Set.of("%ILI_FROM_DB");

    // ili2gpkg does not resolve subfolders of %XTF_DIR, so the wrapper replaces it with the session directory itself.
    private static final String XTF_DIR_PLACEHOLDER = "%XTF_DIR";

    // Session subfolder for received MODEL_FILEs, addressed as %XTF_DIR/models in the model dirs.
    private static final String MODEL_FILES_SUBFOLDER = "models";

    // Session subfolders that can be configured as model dirs.
    private static final List<String> SESSION_SUBFOLDERS = List.of(MODEL_FILES_SUBFOLDER, RepositoryArchiveExtractor.REPOSITORY_SUBFOLDER);

    // Keeps only the relevant parts of the tool default "%ILI_FROM_DB;%XTF_DIR;http://models.interlis.ch/;%JAR_DIR"
    // as the %XTF_DIR and %JAR_DIR do not contain model files and upgrades the URL to HTTPS.
    private static final List<String> DEFAULT_MODEL_DIRS = List.of("%ILI_FROM_DB", "https://models.interlis.ch/");

    private record ProcessingArguments(@Nullable Ili2gpkgFileType outputFileType, List<String> arguments) { }

    private static final Logger LOGGER = Logger.getLogger(Ili2gpkgService.class.getName());
    private static final RepositoryArchiveExtractor REPOSITORY_ARCHIVE_EXTRACTOR = new RepositoryArchiveExtractor();
    private final FileManager fileManager;
    private final IlitoolsRunner ilitoolsRunner;
    private final PrivateNetworkPolicy privateNetworkPolicy;
    private final PluginCatalog pluginCatalog;
    private final @Nullable Timeout toolTimeout;

    /**
     * Creates a new {@link Ili2gpkgService} with the specified file manager and tool runner.
     *
     * @param fileManager the FileManager to use for managing temporary files
     * @param ilitoolsRunner the IlitoolsRunner to use for running the ili2gpkg tool
     * @param privateNetworkPolicy whether model repository URLs may resolve into non-public address ranges
     * @param pluginCatalog the plugins this deployment offers for a request to select
     * @param toolTimeout the timeout for the ili2gpkg process, or {@code null} to disable the timeout
     */
    public Ili2gpkgService(
            FileManager fileManager,
            IlitoolsRunner ilitoolsRunner,
            PrivateNetworkPolicy privateNetworkPolicy,
            PluginCatalog pluginCatalog,
            @Nullable Timeout toolTimeout) {
        this.fileManager = fileManager;
        this.ilitoolsRunner = ilitoolsRunner;
        this.privateNetworkPolicy = privateNetworkPolicy;
        this.pluginCatalog = pluginCatalog;
        this.toolTimeout = toolTimeout;
    }

    @Override
    public String getServiceName() {
        return Ili2gpkgServiceGrpc.SERVICE_NAME;
    }

    @Override
    public HealthCheckResponse.ServingStatus getHealthStatus() {
        try {
            Timeout timeout = new Timeout(5, TimeUnit.SECONDS);
            // The empty string probes the deployment default including its membership in the offered set;
            // every offered version is probed as well, so a defective additional jar surfaces here instead
            // of masquerading as a failed validation of some client's data.
            ilitoolsRunner.run(IlitoolsRunner.Tool.ILI2GPKG, "", List.of("--version"), timeout, false).get();
            for (String version : ilitoolsRunner.availableVersions(IlitoolsRunner.Tool.ILI2GPKG)) {
                ilitoolsRunner.run(IlitoolsRunner.Tool.ILI2GPKG, version, List.of("--version"), timeout, false).get();
            }
            return HealthCheckResponse.ServingStatus.SERVING;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return HealthCheckResponse.ServingStatus.NOT_SERVING;
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Health check failed: ili2gpkg is not available.", e);
            return HealthCheckResponse.ServingStatus.NOT_SERVING;
        }
    }

    @Override
    public StreamObserver<ConvertRequest> convert(StreamObserver<ConvertResponse> responseObserver) {
        return new ConvertObserver(responseObserver);
    }

    private final class ConvertObserver implements StreamObserver<ConvertRequest> {
        private final StreamObserver<ConvertResponse> responseObserver;
        private final ProcessingFileSet<Ili2gpkgFileType> files = new ProcessingFileSet<>(fileManager);
        // Per request, as %XTF_DIR resolves to this request's session directory. Offered repositories serve
        // validations so far, so ili2gpkg takes no %REPOSITORIES entries.
        private final ModelDirValidator modelDirValidator = new ModelDirValidator(
                MODEL_DIR_PLACEHOLDERS, Map.of(XTF_DIR_PLACEHOLDER, files.sessionDirectory()), null, privateNetworkPolicy, DEFAULT_MODEL_DIRS);
        private @Nullable ProcessingFile currentFile;
        private @Nullable ConvertRequestInfo info;
        private @Nullable CompletableFuture<Void> runFuture;
        private boolean cancelled;
        private String modelDirArgument = "";
        private Set<String> requestedPlugins = Set.of();
        private String requestedToolVersion = "";

        ConvertObserver(StreamObserver<ConvertResponse> responseObserver) {
            this.responseObserver = responseObserver;
            if (responseObserver instanceof ServerCallStreamObserver<ConvertResponse> serverObserver) {
                serverObserver.setOnCancelHandler(this::onCancel);
            }
        }

        @Override
        public void onNext(ConvertRequest value) {
            switch (value.getPayloadCase()) {
                case INFO -> onInfo(value.getInfo());
                case FILESTART -> onFileStart(value.getFileStart());
                case CHUNK -> onChunk(value.getChunk());
                default -> {
                    LOGGER.warning("Received request with no payload set.");
                    cancelWithError(Status.INVALID_ARGUMENT.withDescription("Invalid message type."));
                }
            }
        }

        private void onInfo(ConvertRequestInfo info) {
            if (this.info != null) {
                LOGGER.warning("Duplicate info message received.");
                cancelWithError(Status.INVALID_ARGUMENT.withDescription("Duplicate info message sent."));
                return;
            }

            // Rejected here rather than during argument mapping, so that no file is received for a request that cannot run.
            // The plugin ids are resolved against the catalog on every request, so a plugin added to the configured
            // directory is selectable without restarting the service. The tool version is matched against the
            // versions the image ships.
            try {
                modelDirArgument = modelDirValidator.validateAndJoin(info.getModelDirsList());
                ModelDirValidator.validateMetaConfig(info.getMetaConfig());
                ModelDirValidator.validateValidConfig(info.getValidConfig());
                requestedPlugins = pluginCatalog.validate(info.getPluginIdsList());
                requestedToolVersion = validateToolVersion(info.getToolVersion());
                validateTransferFormat(info);
            } catch (IllegalArgumentException e) {
                LOGGER.warning("Rejected request options: " + e.getMessage());
                cancelWithError(Status.INVALID_ARGUMENT.withDescription(e.getMessage()));
                return;
            } catch (IllegalStateException e) {
                LOGGER.log(Level.SEVERE, "Cannot serve the request.", e);
                cancelWithError(Status.ABORTED.withDescription(e.getMessage()));
                return;
            }

            try {
                files.setupSessionDirectory(SESSION_SUBFOLDERS);
            } catch (IOException e) {
                LOGGER.log(Level.SEVERE, "Failed to set up session directory.", e);
                cancelWithError(Status.ABORTED.withDescription("Failed to set up session directory."));
                return;
            }

            this.info = info;
            LOGGER.fine("Received info: " + info);
        }

        private void validateTransferFormat(ConvertRequestInfo info) {
            TransferFormat format = info.getTransferFormat();
            if (format == TransferFormat.UNRECOGNIZED) {
                throw new IllegalArgumentException("Unrecognized transfer format (" + info.getTransferFormatValue() + ").");
            }

            boolean importsTransferFile = switch (info.getOperation()) {
                case OPERATION_IMPORT, OPERATION_UPDATE -> true;
                default -> false;
            };
            if (importsTransferFile && format != TransferFormat.TRANSFER_FORMAT_XTF && format != TransferFormat.TRANSFER_FORMAT_ITF) {
                throw new IllegalArgumentException("Only xtf and itf formats are supported for import or update.");
            }
        }

        private void onFileStart(Ili2gpkgFileStart fileStart) {
            if (info == null) {
                LOGGER.warning("Received file start before info message.");
                cancelWithError(Status.INVALID_ARGUMENT.withDescription("An info message must be sent before the files."));
                return;
            }
            Ili2gpkgFileType type = fileStart.getType();
            String extension = switch (type) {
                case DB_FILE -> "gpkg";
                case MODEL_FILE -> "ili";
                case TRANSFER_FILE -> getTransferFileExtension();
                case REPOSITORY_ARCHIVE -> "zip";
                default -> null;
            };
            if (extension == null) {
                LOGGER.warning("Received invalid file type.");
                cancelWithError(Status.INVALID_ARGUMENT.withDescription("File has an invalid type."));
                return;
            }

            try {
                int fileNumber = files.size() + 1;
                String fileName = "file" + fileNumber;
                // Model files get their own subfolder, so a model dir entry can address exactly them
                // (%XTF_DIR/models) and rank them against the other sources.
                currentFile = type == Ili2gpkgFileType.MODEL_FILE
                        ? files.create(type, MODEL_FILES_SUBFOLDER, fileName, extension)
                        : files.create(type, fileName, extension);
            } catch (IllegalArgumentException e) {
                LOGGER.warning("Invalid argument: " + e.getMessage());
                cancelWithError(Status.INVALID_ARGUMENT.withDescription(e.getMessage()));
            } catch (Exception e) {
                LOGGER.severe("Failed to open output file: " + e);
                cancelWithError(Status.ABORTED.withDescription("Failed to receive file data."));
            }
        }

        private void onChunk(ByteString chunk) {
            if (info == null) {
                LOGGER.warning("Received chunk before info message.");
                cancelWithError(Status.INVALID_ARGUMENT.withDescription("An info message must be sent before the file content."));
                return;
            }
            if (currentFile == null) {
                LOGGER.warning("Received chunk before file start message.");
                cancelWithError(Status.INVALID_ARGUMENT.withDescription("A file start message must be sent before the content."));
                return;
            }

            try {
                LOGGER.fine("Received chunk of size: " + chunk.size());
                chunk.writeTo(currentFile.outputStream());
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Failed to write chunk to file.", e);
                cancelWithError(Status.ABORTED.withDescription("Failed to receive file data."));
            }
        }

        @Override
        public void onError(Throwable t) {
            LOGGER.log(Level.WARNING, "Error in convert", t);
            files.deleteAll();
        }

        @Override
        public void onCompleted() {
            if (files.isEmpty()) {
                LOGGER.warning("No files were transferred, aborting conversion.");
                cancelWithError(Status.ABORTED.withDescription("No files were transferred, aborting conversion."));
                return;
            }

            if (!files.closeAll()) {
                LOGGER.warning("Failed to close output files, aborting conversion.");
                cancelWithError(Status.ABORTED.withDescription("Failed to receive file data."));
                return;
            }

            if (!extractRepositoryArchive()) {
                return;
            }

            try {
                LOGGER.fine("Processing data with ili2gpkg.");
                ProcessingArguments processingArguments = convertRequestToArguments();

                if (cancelled) {
                    LOGGER.info("Processing was cancelled before the tool started, cleaning up session files.");
                    files.deleteAll();
                    return;
                }

                var runFuture = ilitoolsRunner.run(IlitoolsRunner.Tool.ILI2GPKG, requestedToolVersion, processingArguments.arguments(), toolTimeout, true);
                this.runFuture = runFuture;
                var _ = runFuture.handleAsync((_, throwable) -> {
                    if (runFuture.isCancelled()) {
                        LOGGER.info("Processing was cancelled by the client, cleaning up session files.");
                        files.deleteAll();
                        return null;
                    }
                    if (throwable != null) {
                        LOGGER.warning("Processing data with ili2gpkg failed: " + throwable);
                        if (IlitoolsRunner.timedOut(throwable)) {
                            // A timeout says nothing about the data, so the client must not receive it as a failed processing.
                            cancelWithError(Status.ABORTED.withDescription("The ili2gpkg process timed out."));
                            return null;
                        }
                    }

                    boolean success = throwable == null;
                    returnResponse(success, processingArguments);
                    return null;
                });
            } catch (IllegalArgumentException e) {
                // Reaches here from missing or ambiguous input files and the plugin materialization during argument
                // mapping, and from the runner's version backstop in case the offered set ever diverged between the
                // onInfo validation and the start of the tool.
                LOGGER.warning("Rejected during argument mapping: " + e.getMessage());
                cancelWithError(Status.INVALID_ARGUMENT.withDescription(e.getMessage()));
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Failed to start ili2gpkg process.", e);
                cancelWithError(Status.ABORTED.withDescription("Failed to start ili2gpkg process."));
            }
        }

        private void onCancel() {
            cancelled = true;
            if (runFuture != null) {
                LOGGER.info("Client cancelled the processing, terminating the ili2gpkg process.");
                runFuture.cancel(true);
            }
        }

        private void cancelWithError(Status status) {
            // Deleting first makes the observable contract deterministic: when the client sees the error, the
            // session directory is gone. onError is an async handoff to the transport, so cleanup after it
            // races the client's next assertion.
            files.deleteAll();
            responseObserver.onError(status.asRuntimeException());
        }

        // Runs after the received files are closed and before the output files exist. The archive lands in its own
        // subfolder, so its entries cannot collide with any other file of the session. Returns false when the
        // request was cancelled.
        private boolean extractRepositoryArchive() {
            try {
                REPOSITORY_ARCHIVE_EXTRACTOR.extractReceived(files.getAll(Ili2gpkgFileType.REPOSITORY_ARCHIVE));
                return true;
            } catch (IllegalArgumentException e) {
                LOGGER.warning("Rejected repository archive: " + e.getMessage());
                cancelWithError(Status.INVALID_ARGUMENT.withDescription(e.getMessage()));
                return false;
            } catch (IOException e) {
                LOGGER.log(Level.WARNING, "Failed to extract the repository archive.", e);
                cancelWithError(Status.ABORTED.withDescription("Failed to extract the repository archive."));
                return false;
            }
        }

        private ProcessingArguments convertRequestToArguments() {
            List<ProcessingFile> subjects;
            ProcessingFile dbFile;
            Ili2gpkgFileType outputFileType;
            List<String> args = new ArrayList<>();
            if (files.getAll(Ili2gpkgFileType.DB_FILE).size() > 1) {
                throw new IllegalArgumentException("At most one DB file is allowed.");
            }
            switch (Objects.requireNonNull(info).getOperation()) {
                case OPERATION_SCHEMA_IMPORT -> {
                    outputFileType = Ili2gpkgFileType.DB_FILE;
                    subjects = files.getAll(Ili2gpkgFileType.MODEL_FILE);
                    if (subjects.size() != 1) {
                        throw new IllegalArgumentException("Exactly one model file is required for schema import.");
                    }
                    dbFile = files
                            .getSingle(Ili2gpkgFileType.DB_FILE)
                            .orElseGet(() -> files.create(Ili2gpkgFileType.DB_FILE, "output", "gpkg"));
                    args.add("--schemaimport");
                }
                case OPERATION_IMPORT -> {
                    outputFileType = Ili2gpkgFileType.DB_FILE;
                    subjects = files.getAll(Ili2gpkgFileType.TRANSFER_FILE);
                    if (subjects.isEmpty()) {
                        throw new IllegalArgumentException("At least one transfer file is required for import.");
                    }
                    // --doSchemaImport can also create the output gpkg, so an input DB_FILE is not required.
                    boolean doSchemaImport = info.getDoSchemaImport();
                    dbFile = files
                            .getSingle(Ili2gpkgFileType.DB_FILE)
                            .orElseGet(() -> doSchemaImport ? files.create(Ili2gpkgFileType.DB_FILE, "output", "gpkg") : null);
                    args.add("--import");
                }
                case OPERATION_EXPORT -> {
                    outputFileType = Ili2gpkgFileType.TRANSFER_FILE;
                    subjects = List.of(files.create(Ili2gpkgFileType.TRANSFER_FILE, "output", getTransferFileExtension()));
                    if (info.getTransferFormat().equals(TransferFormat.TRANSFER_FORMAT_GML_2_0)) {
                        args.add("--ILIGML20");
                    }
                    dbFile = files.getSingle(Ili2gpkgFileType.DB_FILE).orElse(null);
                    args.add("--export");
                }
                case OPERATION_UPDATE -> {
                    outputFileType = Ili2gpkgFileType.DB_FILE;
                    subjects = files.getAll(Ili2gpkgFileType.TRANSFER_FILE);
                    if (subjects.isEmpty()) {
                        throw new IllegalArgumentException("At least one transfer file is required for update.");
                    }
                    dbFile = files.getSingle(Ili2gpkgFileType.DB_FILE).orElse(null);
                    args.add("--update");
                }
                case OPERATION_VALIDATE -> {
                    // The log and xtf log files are always returned, so validate needs no extra output type.
                    outputFileType = null;
                    subjects = List.of();
                    dbFile = files.getSingle(Ili2gpkgFileType.DB_FILE).orElse(null);
                    args.add("--validate");
                    args.add("--verbose");
                    info = info.toBuilder()
                            .setDisableValidation(false)
                            .build();
                }
                default -> throw new IllegalArgumentException("Unsupported operation: " + info.getOperation());
            }

            if (dbFile == null) {
                throw new IllegalArgumentException("A DB file is required for the requested operation.");
            }

            addArgument(args, "--dbfile", dbFile.filePath().toAbsolutePath().toString());
            addArgument(args, "--models", String.join(";", info.getModelsList()));
            addArgument(args, "--modeldir", modelDirArgument);
            addArgument(args, "--metaConfig", info.getMetaConfig());
            addArgument(args, "--validConfig", info.getValidConfig());
            addArgument(args, "--plugins", materializePlugins().map(Path::toString).orElse(""));
            addArgument(args, "--defaultSrsCode", info.getDefaultSrsCode() > 0 ? Integer.toString(info.getDefaultSrsCode()) : null);
            addArgument(args, "--dataset", info.getDataset());
            addArgument(args, "--topics", String.join(";", info.getTopicsList()));
            addArgument(args, "--baskets", String.join(";", info.getBasketsList()));
            addArgument(args, "--exportModels", String.join(";", info.getExportModelsList()));

            ProcessingFile logFile = files.create(Ili2gpkgFileType.LOG_FILE, "log", "txt");
            addArgument(args, "--log", logFile.filePath().toAbsolutePath().toString());

            ProcessingFile xtfLogFile = files.create(Ili2gpkgFileType.XTF_LOG_FILE, "log", "xtf");
            addArgument(args, "--xtflog", xtfLogFile.filePath().toAbsolutePath().toString());

            addFlag(args, "--disableValidation", info.getDisableValidation());
            addFlag(args, "--createBasketCol", info.getCreateBasketCol());
            addFlag(args, "--sqlEnableNull", info.getSqlEnableNull());
            addFlag(args, "--skipReferenceErrors", info.getSkipReferenceErrors());
            addFlag(args, "--skipGeometryErrors", info.getSkipGeometryErrors());
            addFlag(args, "--importTid", info.getImportTid());
            addFlag(args, "--strokeArcs", info.getStrokeArcs());
            addFlag(args, "--createFk", info.getCreateFk());
            addFlag(args, "--createGeomIdx", info.getCreateGeomIdx());
            addFlag(args, "--createEnumTabs", info.getCreateEnumTabs());
            addFlag(args, "--createTidCol", info.getCreateTidCol());
            addFlag(args, "--beautifyEnumDispName", info.getBeautifyEnumDispName());
            addFlag(args, "--smart1Inheritance", info.getSmart1Inheritance());
            addFlag(args, "--smart2Inheritance", info.getSmart2Inheritance());
            addFlag(args, "--sqlColsAsText", info.getSqlColsAsText());
            addFlag(args, "--doSchemaImport", info.getDoSchemaImport());
            addFlag(args, "--deleteData", info.getDeleteData());
            addFlag(args, "--skipPolygonBuilding", info.getSkipPolygonBuilding());
            addFlag(args, "--importBid", info.getImportBid());
            addFlag(args, "--disableAreaValidation", info.getDisableAreaValidation());
            addFlag(args, "--forceTypeValidation", info.getForceTypeValidation());

            if (!subjects.isEmpty()) {
                String subject = subjects.stream()
                        .map(file -> file.filePath().toAbsolutePath().toString())
                        .collect(Collectors.joining(";"));
                args.add(subject);
            }
            return new ProcessingArguments(outputFileType, args);
        }

        private String getTransferFileExtension() {
            return switch (Objects.requireNonNull(info).getTransferFormat()) {
                case TRANSFER_FORMAT_XTF -> "xtf";
                case TRANSFER_FORMAT_ITF -> "itf";
                case TRANSFER_FORMAT_GML, TRANSFER_FORMAT_GML_2_0 -> "gml";
                // onInfo already rejects UNRECOGNIZED, so this cannot be reached by a request.
                default -> throw new IllegalStateException("Unsupported transfer format: " + info.getTransferFormat());
            };
        }

        private static void addFlag(List<String> args, String flag, boolean enabled) {
            if (enabled) {
                args.add(flag);
            }
        }

        /**
         * Copies the jars of the selected plugins into the plugin subfolder of the session directory. Without a
         * selection nothing is created and {@code --plugins} stays unset, which leaves the tool with its own
         * default; that default points into the tool installation, which carries no plugins.
         */
        private Optional<Path> materializePlugins() {
            if (requestedPlugins.isEmpty()) {
                return Optional.empty();
            }

            try {
                return pluginCatalog.materialize(requestedPlugins, files.sessionDirectory());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        /**
         * Validates the requested tool version against the offered set. Rejected in onInfo so that no file is
         * received for a request that cannot run; the match against the offered set is also what keeps the
         * request value from ever becoming a path.
         */
        private String validateToolVersion(String toolVersion) {
            if (toolVersion.isEmpty()) {
                return toolVersion;
            }

            Set<String> availableVersions = ilitoolsRunner.availableVersions(IlitoolsRunner.Tool.ILI2GPKG);
            if (availableVersions.isEmpty()) {
                // An empty set means the tool home itself is missing or wrong: a deployment fault, not a
                // request fault, so it must not surface as INVALID_ARGUMENT.
                throw new IllegalStateException("No " + IlitoolsRunner.Tool.ILI2GPKG + " versions are offered; the deployment is misconfigured.");
            }
            if (!availableVersions.contains(toolVersion)) {
                throw new IllegalArgumentException("Tool version \"" + toolVersion + "\" is not available, expected one of " + availableVersions + ".");
            }
            return toolVersion;
        }

        private static void addArgument(List<String> args, String argument, @Nullable String value) {
            if (value != null && !value.isEmpty()) {
                args.add(argument);
                args.add(value);
            }
        }

        private void returnResponse(boolean success, ProcessingArguments processingArguments) {
            try {
                responseObserver.onNext(createStatusResponse(success));
                returnFile(responseObserver, Ili2gpkgFileType.LOG_FILE);
                returnFile(responseObserver, Ili2gpkgFileType.XTF_LOG_FILE);
                if (success && processingArguments.outputFileType() != null) {
                    returnFile(responseObserver, processingArguments.outputFileType());
                }
                responseObserver.onCompleted();
            } catch (IOException e) {
                LOGGER.log(Level.WARNING, "Failed to return file data.", e);
                cancelWithError(Status.ABORTED.withDescription("Failed to return file data."));
            } finally {
                files.deleteAll();
            }
        }

        private static ConvertResponse createStatusResponse(boolean success) {
            return ConvertResponse.newBuilder()
                    .setStatus(StatusUpdate.newBuilder()
                            .setSuccess(success)
                            .build())
                    .build();
        }

        private void returnFile(StreamObserver<ConvertResponse> responseObserver, Ili2gpkgFileType fileType) throws IOException {
            ProcessingFile file = files.getSingle(fileType)
                    .orElseThrow(() -> new IllegalStateException("Expected a single file of type " + fileType + " to return."));
            try (InputStream inputStream = file.inputStream()) {
                responseObserver.onNext(ConvertResponse.newBuilder()
                        .setFileStart(Ili2gpkgFileStart.newBuilder()
                                .setType(fileType)
                                .build())
                        .build());

                byte[] buffer = new byte[IlitoolsWrapperServer.RESPONSE_CHUNK_SIZE];
                while (true) {
                    int bytesRead = inputStream.read(buffer);
                    if (bytesRead <= 0) {
                        break;
                    }
                    responseObserver.onNext(ConvertResponse.newBuilder()
                            .setChunk(ByteString.copyFrom(buffer, 0, bytesRead))
                            .build());
                }
            }
        }
    }
}
