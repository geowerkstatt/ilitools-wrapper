package ch.geowerkstatt.ilitoolswrapper.ili2gpkg;

import ch.geowerkstatt.ilitoolswrapper.RecordingStreamObserver;
import ch.geowerkstatt.ilitoolswrapper.files.InMemoryFileManager;
import ch.geowerkstatt.ilitoolswrapper.files.InMemoryProcessingFile;
import ch.geowerkstatt.ilitoolswrapper.modeldir.PrivateNetworkPolicy;
import ch.geowerkstatt.ilitoolswrapper.plugins.PluginCatalog;
import ch.geowerkstatt.ilitoolswrapper.proto.ili2gpkg.ConvertOperation;
import ch.geowerkstatt.ilitoolswrapper.proto.ili2gpkg.ConvertRequest;
import ch.geowerkstatt.ilitoolswrapper.proto.ili2gpkg.ConvertRequestInfo;
import ch.geowerkstatt.ilitoolswrapper.proto.ili2gpkg.ConvertResponse;
import ch.geowerkstatt.ilitoolswrapper.proto.ili2gpkg.TransferFormat;
import ch.geowerkstatt.ilitoolswrapper.proto.ili2gpkg.Ili2gpkgFileStart;
import ch.geowerkstatt.ilitoolswrapper.proto.ili2gpkg.Ili2gpkgFileType;
import ch.geowerkstatt.ilitoolswrapper.runner.IlitoolsRunner;
import ch.geowerkstatt.ilitoolswrapper.runner.IlitoolsRunnerMock;
import com.google.protobuf.ByteString;
import io.grpc.Status;
import io.grpc.health.v1.HealthCheckResponse;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

public final class Ili2gpkgServiceTest {
    @TempDir
    private Path pluginRoot;

    private InMemoryFileManager fileManager;
    private IlitoolsRunnerMock ilitoolsRunner;
    private Ili2gpkgService service;
    private RecordingStreamObserver<ConvertResponse> responseObserver;

    @BeforeEach
    void setUp() {
        fileManager = new InMemoryFileManager();
        ilitoolsRunner = new IlitoolsRunnerMock();
        // Private networks are allowed so that the unit tests never depend on name resolution.
        service = new Ili2gpkgService(fileManager, ilitoolsRunner, PrivateNetworkPolicy.ALLOW, new PluginCatalog(pluginRoot), new IlitoolsRunner.Timeout(30, TimeUnit.SECONDS));
        responseObserver = new RecordingStreamObserver<>();
    }

    @Test
    void convertAcceptsRequestData() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(Ili2gpkgFileType.MODEL_FILE));
        requestObserver.onNext(chunk("data"));
        InMemoryProcessingFile created = fileManager.lastCreatedFile();
        requestObserver.onCompleted();

        assertArrayEquals("data".getBytes(StandardCharsets.UTF_8), created.contents());
        assertTrue(created.isClosed(), "File should be closed once the request completes.");

        assertHasResponses(true, Ili2gpkgFileType.LOG_FILE, Ili2gpkgFileType.XTF_LOG_FILE, Ili2gpkgFileType.DB_FILE);
    }

    @Test
    void convertAssemblesReceivedChunks() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(Ili2gpkgFileType.MODEL_FILE));
        requestObserver.onNext(chunk("Hello"));
        requestObserver.onNext(chunk(" "));
        requestObserver.onNext(chunk("World"));
        InMemoryProcessingFile created = fileManager.lastCreatedFile();
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        assertEquals(4, fileManager.createdFiles().size(), "File manager should create uploaded and output files");

        assertArrayEquals("Hello World".getBytes(StandardCharsets.UTF_8), created.contents());
        assertTrue(created.isClosed(), "File should be closed once the request completes.");

        assertHasResponses(true, Ili2gpkgFileType.LOG_FILE, Ili2gpkgFileType.XTF_LOG_FILE, Ili2gpkgFileType.DB_FILE);
    }

    @Test
    void convertHandlesMultipleFiles() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(info(ConvertOperation.OPERATION_IMPORT));
        requestObserver.onNext(fileStart(Ili2gpkgFileType.TRANSFER_FILE));
        requestObserver.onNext(chunk("<TRANSFER>"));
        requestObserver.onNext(chunk("</TRANSFER>"));
        InMemoryProcessingFile xtfFile1 = fileManager.lastCreatedFile();

        requestObserver.onNext(fileStart(Ili2gpkgFileType.TRANSFER_FILE));
        requestObserver.onNext(chunk("<TRANSFER/>"));
        InMemoryProcessingFile xtfFile2 = fileManager.lastCreatedFile();

        requestObserver.onNext(fileStart(Ili2gpkgFileType.DB_FILE));
        requestObserver.onNext(chunk("Hello World"));
        InMemoryProcessingFile dbFile = fileManager.lastCreatedFile();

        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        assertEquals(5, fileManager.createdFiles().size(), "File manager should create uploaded and output files");

        assertArrayEquals("<TRANSFER></TRANSFER>".getBytes(StandardCharsets.UTF_8), xtfFile1.contents());
        assertTrue(xtfFile1.isClosed(), "File should be closed once the request completes.");

        assertArrayEquals("<TRANSFER/>".getBytes(StandardCharsets.UTF_8), xtfFile2.contents());
        assertTrue(xtfFile2.isClosed(), "File should be closed once the request completes.");

        assertArrayEquals("Hello World".getBytes(StandardCharsets.UTF_8), dbFile.contents());
        assertTrue(dbFile.isClosed(), "File should be closed once the request completes.");

        assertHasResponses(true, Ili2gpkgFileType.LOG_FILE, Ili2gpkgFileType.XTF_LOG_FILE, Ili2gpkgFileType.DB_FILE);
    }

    @Test
    void convertPassesInfoOptionsAsArguments() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(ConvertRequest.newBuilder()
                .setInfo(ConvertRequestInfo.newBuilder()
                        .setOperation(ConvertOperation.OPERATION_SCHEMA_IMPORT)
                        .addModels("ModelA")
                        .addModels("ModelB")
                        .setDefaultSrsCode(2056)
                        .setDisableValidation(true)
                        .setCreateBasketCol(true)
                        .setSqlEnableNull(true)
                        .setSkipReferenceErrors(true)
                        .setSkipGeometryErrors(true)
                        .setImportTid(true)
                        .setStrokeArcs(true))
                .build());
        requestObserver.onNext(fileStart(Ili2gpkgFileType.MODEL_FILE));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");
        assertEquals(IlitoolsRunnerMock.Tool.ILI2GPKG, arguments.tool());

        List<String> args = arguments.args();
        assertTrue(args.contains("--log"), "The runner should redirect the output to a log file.");
        assertArgumentWithValue(args, "--models", "ModelA;ModelB");
        assertArgumentWithValue(args, "--defaultSrsCode", "2056");
        assertTrue(args.contains("--disableValidation"));
        assertTrue(args.contains("--createBasketCol"));
        assertTrue(args.contains("--sqlEnableNull"));
        assertTrue(args.contains("--skipReferenceErrors"));
        assertTrue(args.contains("--skipGeometryErrors"));
        assertTrue(args.contains("--importTid"));
        assertTrue(args.contains("--strokeArcs"));

        assertHasResponses(true, Ili2gpkgFileType.LOG_FILE, Ili2gpkgFileType.XTF_LOG_FILE, Ili2gpkgFileType.DB_FILE);
    }

    @Test
    void convertOmitsDisabledInfoOptions() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(Ili2gpkgFileType.MODEL_FILE));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");
        assertEquals(IlitoolsRunnerMock.Tool.ILI2GPKG, arguments.tool());

        List<String> args = arguments.args();
        assertTrue(args.contains("--log"), "The runner should redirect the output to a log file.");
        assertFalse(args.contains("--models"));
        assertFalse(args.contains("--defaultSrsCode"));
        assertFalse(args.contains("--disableValidation"));
        assertFalse(args.contains("--createBasketCol"));
        assertFalse(args.contains("--sqlEnableNull"));
        assertFalse(args.contains("--skipReferenceErrors"));
        assertFalse(args.contains("--skipGeometryErrors"));
        assertFalse(args.contains("--importTid"));
        assertFalse(args.contains("--strokeArcs"));
        // The Ili2gpkgService falls back to the default model dir if no model dirs are specified.
        assertArgumentWithValue(args, "--modeldir", "%ILI_FROM_DB;https://models.interlis.ch/");
        assertFalse(args.contains("--metaConfig"));

        assertHasResponses(true, Ili2gpkgFileType.LOG_FILE, Ili2gpkgFileType.XTF_LOG_FILE, Ili2gpkgFileType.DB_FILE);
    }

    @Test
    void validateRemovesDisableValidation() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        ConvertRequest request = ConvertRequest.newBuilder()
                .setInfo(ConvertRequestInfo.newBuilder()
                        .setOperation(ConvertOperation.OPERATION_VALIDATE)
                        .setDisableValidation(true))
                .build();
        requestObserver.onNext(request);
        requestObserver.onNext(fileStart(Ili2gpkgFileType.DB_FILE));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");
        assertEquals(IlitoolsRunnerMock.Tool.ILI2GPKG, arguments.tool());

        List<String> args = arguments.args();
        assertFalse(args.contains("--disableValidation"));

        assertHasResponses(true, Ili2gpkgFileType.LOG_FILE, Ili2gpkgFileType.XTF_LOG_FILE);
    }

    @Test
    void convertPassesModelRepositoryOptionsAsArguments() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(ConvertRequest.newBuilder()
                .setInfo(ConvertRequestInfo.newBuilder()
                        .setOperation(ConvertOperation.OPERATION_SCHEMA_IMPORT)
                        .addModelDirs("%ILI_FROM_DB")
                        .addModelDirs("%XTF_DIR")
                        .addModelDirs("%XTF_DIR/models")
                        .addModelDirs("https://models.interlis.ch/")
                        .setMetaConfig("ilidata:DEFAULT"))
                .build());
        requestObserver.onNext(fileStart(Ili2gpkgFileType.MODEL_FILE));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");

        // The wrapper resolves %XTF_DIR to the session directory itself, including any subpath.
        List<String> args = arguments.args();
        Path sessionDirectory = Objects.requireNonNull(fileManager.lastCreatedFile().filePath().toAbsolutePath().getParent());
        assertArgumentWithValue(args, "--modeldir", "%ILI_FROM_DB;" + sessionDirectory + ";" + sessionDirectory.resolve("models") + ";https://models.interlis.ch/");
        assertArgumentWithValue(args, "--metaConfig", "ilidata:DEFAULT");

        assertHasResponses(true, Ili2gpkgFileType.LOG_FILE, Ili2gpkgFileType.XTF_LOG_FILE, Ili2gpkgFileType.DB_FILE);
    }

    @Test
    void invalidModelDirIsRejectedBeforeAnyFileIsReceived() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(ConvertRequest.newBuilder()
                .setInfo(ConvertRequestInfo.newBuilder()
                        .setOperation(ConvertOperation.OPERATION_SCHEMA_IMPORT)
                        .addModelDirs("/etc/models"))
                .build());

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertTrue(fileManager.createdFiles().isEmpty(), "No file should be created for a rejected request.");
        assertNull(ilitoolsRunner.lastArguments(), "ili2gpkg should not run for a rejected request.");
    }

    @Test
    void placeholderOfOtherToolIsRejected() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(ConvertRequest.newBuilder()
                .setInfo(ConvertRequestInfo.newBuilder()
                        .setOperation(ConvertOperation.OPERATION_SCHEMA_IMPORT)
                        .addModelDirs("%ITF_DIR"))
                .build());

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertNull(ilitoolsRunner.lastArguments(), "ili2gpkg should not run for a rejected request.");
    }

    @Test
    void unknownPluginIsRejected() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        // The catalog directory of this test is empty, so no id is on offer. ili2gpkg takes the same --plugins
        // option as ilivalidator and can validate, so the selection has to work here too.
        requestObserver.onNext(ConvertRequest.newBuilder()
                .setInfo(ConvertRequestInfo.newBuilder()
                        .setOperation(ConvertOperation.OPERATION_VALIDATE)
                        .addPluginIds("geow-interlis-functions"))
                .build());

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertNull(ilitoolsRunner.lastArguments(), "ili2gpkg should not run for a rejected request.");
    }

    @Test
    void metaConfigFilePathIsRejected() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(ConvertRequest.newBuilder()
                .setInfo(ConvertRequestInfo.newBuilder()
                        .setOperation(ConvertOperation.OPERATION_SCHEMA_IMPORT)
                        .setMetaConfig("profile.toml"))
                .build());

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertNull(ilitoolsRunner.lastArguments(), "ili2gpkg should not run for a rejected request.");
    }

    @Test
    void validatePassesValidConfigAsArgument() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(ConvertRequest.newBuilder()
                .setInfo(ConvertRequestInfo.newBuilder()
                        .setOperation(ConvertOperation.OPERATION_VALIDATE)
                        .setValidConfig("ilidata:ch.geow.validconfig"))
                .build());
        requestObserver.onNext(fileStart(Ili2gpkgFileType.DB_FILE));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");
        assertArgumentWithValue(arguments.args(), "--validConfig", "ilidata:ch.geow.validconfig");
    }

    @Test
    void validConfigFilePathIsRejected() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(ConvertRequest.newBuilder()
                .setInfo(ConvertRequestInfo.newBuilder()
                        .setOperation(ConvertOperation.OPERATION_VALIDATE)
                        .setValidConfig("/app/processing/other-session/config.toml"))
                .build());

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertNull(ilitoolsRunner.lastArguments(), "ili2gpkg should not run for a rejected request.");
    }

    public static Stream<Arguments> expectedFileTypeProvider() {
        return Stream.of(
                Arguments.of(ConvertOperation.OPERATION_SCHEMA_IMPORT, Ili2gpkgFileType.DB_FILE, List.of(Ili2gpkgFileType.MODEL_FILE)),
                Arguments.of(ConvertOperation.OPERATION_IMPORT, Ili2gpkgFileType.DB_FILE, List.of(Ili2gpkgFileType.TRANSFER_FILE, Ili2gpkgFileType.DB_FILE)),
                Arguments.of(ConvertOperation.OPERATION_EXPORT, Ili2gpkgFileType.TRANSFER_FILE, List.of(Ili2gpkgFileType.DB_FILE)),
                Arguments.of(ConvertOperation.OPERATION_UPDATE, Ili2gpkgFileType.DB_FILE, List.of(Ili2gpkgFileType.TRANSFER_FILE, Ili2gpkgFileType.DB_FILE)),
                Arguments.of(ConvertOperation.OPERATION_VALIDATE, null, List.of(Ili2gpkgFileType.DB_FILE))
        );
    }

    @ParameterizedTest
    @MethodSource("expectedFileTypeProvider")
    void operationReturnsExpectedFileType(ConvertOperation operation, Ili2gpkgFileType resultType, List<Ili2gpkgFileType> inputFiles) {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(info(operation));
        for (Ili2gpkgFileType inputFile : inputFiles) {
            requestObserver.onNext(fileStart(inputFile));
            requestObserver.onNext(chunk("data"));
        }
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");
        assertEquals(IlitoolsRunnerMock.Tool.ILI2GPKG, arguments.tool());

        var expectedFileTypes = resultType == null
                ? new Ili2gpkgFileType[]{Ili2gpkgFileType.LOG_FILE, Ili2gpkgFileType.XTF_LOG_FILE}
                : new Ili2gpkgFileType[]{Ili2gpkgFileType.LOG_FILE, Ili2gpkgFileType.XTF_LOG_FILE, resultType};
        assertHasResponses(true, expectedFileTypes);
    }

    @Test
    void operationWithoutItsRequiredFilesIsRejected() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        // Import needs at least one transfer file next to the database file.
        requestObserver.onNext(info(ConvertOperation.OPERATION_IMPORT));
        requestObserver.onNext(fileStart(Ili2gpkgFileType.DB_FILE));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertNull(ilitoolsRunner.lastArguments(), "ili2gpkg should not run when a required file is missing.");
    }

    public static Stream<Arguments> multipleDbFilesProvider() {
        return Stream.of(
                Arguments.of(ConvertOperation.OPERATION_SCHEMA_IMPORT, false, List.of(Ili2gpkgFileType.MODEL_FILE)),
                Arguments.of(ConvertOperation.OPERATION_IMPORT, false, List.of(Ili2gpkgFileType.TRANSFER_FILE)),
                Arguments.of(ConvertOperation.OPERATION_IMPORT, true, List.of(Ili2gpkgFileType.TRANSFER_FILE)),
                Arguments.of(ConvertOperation.OPERATION_EXPORT, false, List.of()),
                Arguments.of(ConvertOperation.OPERATION_UPDATE, false, List.of(Ili2gpkgFileType.TRANSFER_FILE)),
                Arguments.of(ConvertOperation.OPERATION_VALIDATE, false, List.of())
        );
    }

    @ParameterizedTest
    @MethodSource("multipleDbFilesProvider")
    void operationWithMultipleDbFilesIsRejected(ConvertOperation operation, boolean doSchemaImport, List<Ili2gpkgFileType> otherInputFiles) {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(ConvertRequest.newBuilder()
                .setInfo(ConvertRequestInfo.newBuilder()
                        .setOperation(operation)
                        .setDoSchemaImport(doSchemaImport))
                .build());
        for (Ili2gpkgFileType inputFile : otherInputFiles) {
            requestObserver.onNext(fileStart(inputFile));
            requestObserver.onNext(chunk("data"));
        }
        requestObserver.onNext(fileStart(Ili2gpkgFileType.DB_FILE));
        requestObserver.onNext(chunk("first db"));
        requestObserver.onNext(fileStart(Ili2gpkgFileType.DB_FILE));
        requestObserver.onNext(chunk("second db"));
        requestObserver.onCompleted();

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertNull(ilitoolsRunner.lastArguments(), "ili2gpkg should not run when the database file is ambiguous.");
    }

    @Test
    void schemaImportAllowsExistingDatabase() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(info(ConvertOperation.OPERATION_SCHEMA_IMPORT));
        requestObserver.onNext(fileStart(Ili2gpkgFileType.MODEL_FILE));
        requestObserver.onNext(chunk("model file"));
        requestObserver.onNext(fileStart(Ili2gpkgFileType.DB_FILE));
        requestObserver.onNext(chunk("db file"));
        InMemoryProcessingFile uploadedDb = fileManager.lastCreatedFile();
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");
        assertEquals(IlitoolsRunnerMock.Tool.ILI2GPKG, arguments.tool());
        assertArgumentWithValue(arguments.args(), "--dbfile", uploadedDb.filePath().toAbsolutePath().toString());

        assertHasResponses(true, Ili2gpkgFileType.LOG_FILE, Ili2gpkgFileType.XTF_LOG_FILE, Ili2gpkgFileType.DB_FILE);
    }

    public static Stream<Arguments> importTransferFormatProvider() {
        return Stream.of(
                Arguments.of(TransferFormat.TRANSFER_FORMAT_XTF, ".xtf"),
                Arguments.of(TransferFormat.TRANSFER_FORMAT_ITF, ".itf")
        );
    }

    @ParameterizedTest
    @MethodSource("importTransferFormatProvider")
    void importUsesTransferFileOfRequestedFormat(TransferFormat transferFormat, String expectedExtension) {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(ConvertRequest.newBuilder()
                .setInfo(ConvertRequestInfo.newBuilder()
                        .setOperation(ConvertOperation.OPERATION_IMPORT)
                        .setTransferFormat(transferFormat))
                .build());
        requestObserver.onNext(fileStart(Ili2gpkgFileType.TRANSFER_FILE));
        requestObserver.onNext(chunk("data"));
        requestObserver.onNext(fileStart(Ili2gpkgFileType.DB_FILE));
        requestObserver.onNext(chunk("db"));
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");
        // ili2gpkg picks the import format from the extension of the transfer file, the last argument.
        String transferFile = arguments.args().getLast();
        assertTrue(transferFile.endsWith(expectedExtension), "Unexpected transfer file: " + transferFile);

        assertHasResponses(true, Ili2gpkgFileType.LOG_FILE, Ili2gpkgFileType.XTF_LOG_FILE, Ili2gpkgFileType.DB_FILE);
    }

    public static Stream<Arguments> importRejectedTransferFormatProvider() {
        return Stream.of(
                Arguments.of(TransferFormat.TRANSFER_FORMAT_GML),
                Arguments.of(TransferFormat.TRANSFER_FORMAT_GML_2_0)
        );
    }

    @ParameterizedTest
    @MethodSource("importRejectedTransferFormatProvider")
    void importRejectsUnsupportedTransferFormat(TransferFormat transferFormat) {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(ConvertRequest.newBuilder()
                .setInfo(ConvertRequestInfo.newBuilder()
                        .setOperation(ConvertOperation.OPERATION_IMPORT)
                        .setTransferFormat(transferFormat))
                .build());

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNull(arguments, "The runner should not have been invoked.");
    }

    public static Stream<Arguments> exportTransferFormatProvider() {
        return Stream.of(
                Arguments.of(TransferFormat.TRANSFER_FORMAT_XTF, ".xtf", false),
                Arguments.of(TransferFormat.TRANSFER_FORMAT_ITF, ".itf", false),
                Arguments.of(TransferFormat.TRANSFER_FORMAT_GML, ".gml", false),
                Arguments.of(TransferFormat.TRANSFER_FORMAT_GML_2_0, ".gml", true)
        );
    }

    @ParameterizedTest
    @MethodSource("exportTransferFormatProvider")
    void exportWritesTransferFileOfRequestedFormat(TransferFormat transferFormat, String expectedExtension, boolean expectedIliGml20) {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(ConvertRequest.newBuilder()
                .setInfo(ConvertRequestInfo.newBuilder()
                        .setOperation(ConvertOperation.OPERATION_EXPORT)
                        .setTransferFormat(transferFormat))
                .build());
        requestObserver.onNext(fileStart(Ili2gpkgFileType.DB_FILE));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");
        // ili2gpkg picks the export format from the extension of the transfer file, the last argument.
        String transferFile = arguments.args().getLast();
        assertTrue(transferFile.endsWith(expectedExtension), "Unexpected transfer file: " + transferFile);
        assertEquals(expectedIliGml20, arguments.args().contains("--ILIGML20"), expectedIliGml20 ? "Missing --ILIGML20 argument." : "Unexpected --ILIGML20 argument.");

        assertHasResponses(true, Ili2gpkgFileType.LOG_FILE, Ili2gpkgFileType.XTF_LOG_FILE, Ili2gpkgFileType.TRANSFER_FILE);
    }

    @Test
    void unrecognizedTransferFormatIsRejected() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(ConvertRequest.newBuilder()
                .setInfo(ConvertRequestInfo.newBuilder()
                        .setOperation(ConvertOperation.OPERATION_EXPORT)
                        .setTransferFormatValue(99))
                .build());

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertNull(ilitoolsRunner.lastArguments(), "ili2gpkg should not run for a rejected request.");
    }

    @Test
    void schemaImportWithMultipleModelFilesIsRejected() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(info(ConvertOperation.OPERATION_SCHEMA_IMPORT));
        requestObserver.onNext(fileStart(Ili2gpkgFileType.MODEL_FILE));
        requestObserver.onNext(chunk("first"));
        requestObserver.onNext(fileStart(Ili2gpkgFileType.MODEL_FILE));
        requestObserver.onNext(chunk("second"));
        requestObserver.onCompleted();

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertNull(ilitoolsRunner.lastArguments(), "ili2gpkg should not run for an ambiguous schema import.");
    }

    @Test
    void chunkBeforeInfoIsRejected() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(chunk("data"));

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertTrue(fileManager.createdFiles().isEmpty());
    }

    @Test
    void fileStartBeforeInfoIsRejected() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(fileStart(Ili2gpkgFileType.DB_FILE));

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertTrue(fileManager.createdFiles().isEmpty());
    }

    @Test
    void repositoryArchiveIsReceivedAsZipFile() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(Ili2gpkgFileType.REPOSITORY_ARCHIVE));
        requestObserver.onNext(chunk("PK"));

        assertNull(responseObserver.error());
        InMemoryProcessingFile created = fileManager.lastCreatedFile();
        assertTrue(created.filePath().toString().endsWith(".zip"), "The archive should be stored as a zip file, but was " + created.filePath());
    }

    @Test
    void multipleRepositoryArchivesAreRejected() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(Ili2gpkgFileType.MODEL_FILE));
        requestObserver.onNext(chunk("data"));
        requestObserver.onNext(fileStart(Ili2gpkgFileType.REPOSITORY_ARCHIVE));
        requestObserver.onNext(chunk("first"));
        requestObserver.onNext(fileStart(Ili2gpkgFileType.REPOSITORY_ARCHIVE));
        requestObserver.onNext(chunk("second"));
        requestObserver.onCompleted();

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertNull(ilitoolsRunner.lastArguments(), "ili2gpkg should not run when more than one archive is sent.");
    }

    @Test
    void duplicateInfoIsRejected() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(info());

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
    }

    @Test
    void completingWithoutContentIsRejected() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onCompleted();

        assertNotNull(responseObserver.error());
        assertFalse(responseObserver.isCompleted());
        assertEquals(Status.Code.ABORTED, statusCodeOf(responseObserver.error()));
    }

    @Test
    void fileManagerFailureIsPropagated() {
        fileManager.failNextCreationWith(new IllegalStateException("disk full"));
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(Ili2gpkgFileType.DB_FILE));

        assertNotNull(responseObserver.error());
        assertTrue(fileManager.createdFiles().isEmpty());
    }

    @Test
    void reportsRunFailure() {
        ilitoolsRunner.failRunWith(new RuntimeException("process failed"));
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(Ili2gpkgFileType.MODEL_FILE));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        assertHasResponses(false, Ili2gpkgFileType.LOG_FILE, Ili2gpkgFileType.XTF_LOG_FILE);
    }

    @Test
    void abortsTheCallWhenTheToolTimesOut() {
        // Wrapped the way the services see the failure of a real run whose timeout elapsed.
        ilitoolsRunner.failRunWith(new CompletionException(new TimeoutException("Tool ILI2GPKG timed out.")));
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(Ili2gpkgFileType.MODEL_FILE));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        assertThrows(ExecutionException.class, () -> responseObserver.completion().get(10, TimeUnit.SECONDS));
        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.ABORTED, statusCodeOf(responseObserver.error()));
        assertTrue(responseObserver.values().isEmpty(), "A timeout must not reach the client as a failed processing.");
    }

    @Test
    void validateReturnsXtfLogOnFailure() {
        ilitoolsRunner.failRunWith(new RuntimeException("validation failed"));
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(info(ConvertOperation.OPERATION_VALIDATE));
        requestObserver.onNext(fileStart(Ili2gpkgFileType.DB_FILE));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        assertHasResponses(false, Ili2gpkgFileType.LOG_FILE, Ili2gpkgFileType.XTF_LOG_FILE);
    }

    @Test
    void returnsHealthyOnSuccess() {
        ilitoolsRunner.offerVersions("5.5.2", "5.4.0");

        assertEquals(HealthCheckResponse.ServingStatus.SERVING, service.getHealthStatus());

        // The default is always probed first; the per-call assertions below pin that first probe down the
        // same way the single-probe check used to, before the full probe order is checked separately.
        List<IlitoolsRunnerMock.Arguments> allArguments = ilitoolsRunner.allArguments();
        assertFalse(allArguments.isEmpty(), "The runner should have been invoked.");
        IlitoolsRunnerMock.Arguments arguments = allArguments.getFirst();
        assertEquals(IlitoolsRunnerMock.Tool.ILI2GPKG, arguments.tool());
        assertEquals(List.of("--version"), arguments.args());
        assertNotNull(arguments.timeout(), "The health check should use a timeout.");
        assertEquals("", arguments.toolVersion(), "The health check must probe the deployment default.");

        List<String> probedVersions = allArguments.stream().map(IlitoolsRunnerMock.Arguments::toolVersion).toList();
        assertEquals(List.of("", "5.4.0", "5.5.2"), probedVersions, "The health check must probe the default and every offered version.");
    }

    @Test
    void returnsUnhealthyOnError() {
        ilitoolsRunner.failRunWith(new RuntimeException("process failed"));
        assertEquals(HealthCheckResponse.ServingStatus.NOT_SERVING, service.getHealthStatus());

        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");
        assertEquals(IlitoolsRunnerMock.Tool.ILI2GPKG, arguments.tool());
        assertEquals(List.of("--version"), arguments.args());
        assertNotNull(arguments.timeout(), "The health check should use a timeout.");
        assertEquals("", arguments.toolVersion(), "The health check must probe the deployment default.");
    }

    @Test
    void unknownToolVersionIsRejected() {
        ilitoolsRunner.offerVersions("5.5.2");
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(ConvertRequest.newBuilder()
                .setInfo(ConvertRequestInfo.newBuilder()
                        .setToolVersion("5.0.0"))
                .build());

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertTrue(fileManager.createdFiles().isEmpty(), "No file should be created for a rejected request.");
        assertNull(ilitoolsRunner.lastArguments(), "ili2gpkg should not run for a rejected request.");
    }

    @Test
    void toolVersionWithoutAnyOfferedVersionIsAServerFault() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        // The mock offers no versions, mirroring a missing or unreadable tool home. That is a deployment
        // fault, so the client must see ABORTED and not an INVALID_ARGUMENT it cannot fix.
        requestObserver.onNext(ConvertRequest.newBuilder()
                .setInfo(ConvertRequestInfo.newBuilder()
                        .setToolVersion("5.5.2"))
                .build());

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.ABORTED, statusCodeOf(responseObserver.error()));
        assertTrue(fileManager.createdFiles().isEmpty(), "No file should be created for a rejected request.");
        assertNull(ilitoolsRunner.lastArguments(), "ili2gpkg should not run for a rejected request.");
    }

    @Test
    void requestedToolVersionIsPassedToTheRunner() {
        ilitoolsRunner.offerVersions("5.5.2", "5.4.0");
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(ConvertRequest.newBuilder()
                .setInfo(ConvertRequestInfo.newBuilder()
                        .setOperation(ConvertOperation.OPERATION_SCHEMA_IMPORT)
                        .setToolVersion("5.4.0"))
                .build());
        requestObserver.onNext(fileStart(Ili2gpkgFileType.MODEL_FILE));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");
        assertEquals("5.4.0", arguments.toolVersion());
        // The version selects the jar, it is not a tool option.
        assertFalse(arguments.args().contains("5.4.0"), "The version must not appear in the CLI arguments.");
        assertEquals(IlitoolsRunnerMock.Tool.ILI2GPKG, ilitoolsRunner.versionsQueriedFor(), "The service must consult its own tool's versions.");

        assertHasResponses(true, Ili2gpkgFileType.LOG_FILE, Ili2gpkgFileType.XTF_LOG_FILE, Ili2gpkgFileType.DB_FILE);
    }

    @Test
    void emptyToolVersionRunsTheDefault() {
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(Ili2gpkgFileType.MODEL_FILE));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");
        assertEquals("", arguments.toolVersion(), "Without a selection the deployment default must run.");

        assertHasResponses(true, Ili2gpkgFileType.LOG_FILE, Ili2gpkgFileType.XTF_LOG_FILE, Ili2gpkgFileType.DB_FILE);
    }

    @Test
    void clientCancellationCancelsToolRun() throws Exception {
        ilitoolsRunner.holdNextRun();
        StreamObserver<ConvertRequest> requestObserver = service.convert(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(Ili2gpkgFileType.MODEL_FILE));
        requestObserver.onNext(chunk("data"));
        InMemoryProcessingFile transferFile = fileManager.lastCreatedFile();
        requestObserver.onCompleted();

        assertTrue(responseObserver.hasCancelHandler(), "The service must register a cancel handler for a server call.");
        CompletableFuture<Void> pendingRun = ilitoolsRunner.pendingRun();
        assertNotNull(pendingRun, "The runner should have been invoked.");
        assertFalse(pendingRun.isDone(), "The tool should be running before cancellation.");

        responseObserver.cancel();

        assertTrue(pendingRun.isCancelled(), "Cancelling the call must cancel the tool run so the process is destroyed.");
        assertTrue(waitUntil(transferFile::isClosed), "The session files should be cleaned up after cancellation.");
        assertNull(responseObserver.error(), "A cancelled call must not receive an error response.");
        assertTrue(responseObserver.values().isEmpty(), "A cancelled call must not receive any response.");
    }

    private static boolean waitUntil(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(10);
        }
        return condition.getAsBoolean();
    }

    private static void assertArgumentWithValue(List<String> args, String name, String value) {
        int index = args.indexOf(name);
        assertTrue(index >= 0, "Expected argument " + name + " to be present.");
        assertTrue(index + 1 < args.size(), "Expected a value after " + name + ".");
        assertEquals(value, args.get(index + 1), "Unexpected value for " + name + ".");
    }

    void assertHasResponses(boolean success, Ili2gpkgFileType... expectedFiles) {
        assertDoesNotThrow(() -> responseObserver.completion().get(10, TimeUnit.SECONDS));

        List<ConvertResponse> responses = responseObserver.values();
        int expectedResponseCount = expectedFiles.length + 1; // include status response
        assertEquals(expectedResponseCount, responses.size(), "Unexpected number of responses.");
        assertEquals(ConvertResponse.PayloadCase.STATUS, responses.getFirst().getPayloadCase(), "First response should be status.");
        assertEquals(success, responses.getFirst().getStatus().getSuccess(), "Unexpected success status in response.");

        for (int i = 0; i < expectedFiles.length; i++) {
            ConvertResponse response = responses.get(i + 1);
            assertEquals(ConvertResponse.PayloadCase.FILESTART, response.getPayloadCase(), "Expected file start response at index " + (i + 1));
            assertEquals(expectedFiles[i], response.getFileStart().getType(), "Unexpected file type at index " + (i + 1));
            // the mocks do not provide any file content (chunks)
        }
    }

    private static Status.Code statusCodeOf(Throwable error) {
        Status status = Status.fromThrowable(error);
        return status.getCode();
    }

    private static ConvertRequest info() {
        return info(ConvertOperation.OPERATION_SCHEMA_IMPORT);
    }

    private static ConvertRequest info(ConvertOperation operation) {
        return ConvertRequest.newBuilder()
                .setInfo(ConvertRequestInfo.newBuilder()
                        .setOperation(operation))
                .build();
    }

    private static ConvertRequest fileStart(Ili2gpkgFileType fileType) {
        return ConvertRequest.newBuilder()
                .setFileStart(Ili2gpkgFileStart.newBuilder()
                        .setType(fileType))
                .build();
    }

    private static ConvertRequest chunk(String content) {
        return ConvertRequest.newBuilder()
                .setChunk(ByteString.copyFromUtf8(content))
                .build();
    }
}
