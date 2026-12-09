package ch.geowerkstatt.ilitoolswrapper.ilivalidator;

import ch.geowerkstatt.ilitoolswrapper.RecordingStreamObserver;
import ch.geowerkstatt.ilitoolswrapper.files.InMemoryFileManager;
import ch.geowerkstatt.ilitoolswrapper.files.InMemoryProcessingFile;
import ch.geowerkstatt.ilitoolswrapper.modeldir.PrivateNetworkPolicy;
import ch.geowerkstatt.ilitoolswrapper.modeldir.RepositoryCatalog;
import ch.geowerkstatt.ilitoolswrapper.plugins.PluginCatalog;
import ch.geowerkstatt.ilitoolswrapper.proto.ilivalidator.IlivalidatorFileStart;
import ch.geowerkstatt.ilitoolswrapper.proto.ilivalidator.IlivalidatorFileType;
import ch.geowerkstatt.ilitoolswrapper.proto.ilivalidator.ValidateRequest;
import ch.geowerkstatt.ilitoolswrapper.proto.ilivalidator.ValidateRequestInfo;
import ch.geowerkstatt.ilitoolswrapper.proto.ilivalidator.ValidateResponse;
import ch.geowerkstatt.ilitoolswrapper.runner.IlitoolsRunner;
import ch.geowerkstatt.ilitoolswrapper.runner.IlitoolsRunnerMock;
import com.google.protobuf.ByteString;
import io.grpc.Status;
import io.grpc.health.v1.HealthCheckResponse;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;

public final class IlivalidatorServiceTest {
    @TempDir
    private Path pluginRoot;

    @TempDir
    private Path repositoryRoot;

    private InMemoryFileManager fileManager;
    private IlitoolsRunnerMock ilitoolsRunner;
    private IlivalidatorService service;
    private RecordingStreamObserver<ValidateResponse> responseObserver;

    @BeforeEach
    void setUp() {
        fileManager = new InMemoryFileManager();
        ilitoolsRunner = new IlitoolsRunnerMock();
        // Private networks are allowed so that the unit tests never depend on name resolution.
        service = new IlivalidatorService(
                fileManager,
                ilitoolsRunner,
                PrivateNetworkPolicy.ALLOW,
                new PluginCatalog(pluginRoot),
                new RepositoryCatalog(repositoryRoot),
                new IlitoolsRunner.Timeout(30, TimeUnit.SECONDS));
        responseObserver = new RecordingStreamObserver<>();
    }

    @Test
    void validateAcceptsRequestData() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("data"));
        InMemoryProcessingFile created = fileManager.lastCreatedFile();
        requestObserver.onCompleted();

        assertArrayEquals("data".getBytes(StandardCharsets.UTF_8), created.contents());
        assertTrue(created.isClosed(), "File should be closed once the request completes.");

        assertHasResponses(true, IlivalidatorFileType.LOG_FILE, IlivalidatorFileType.XTF_LOG_FILE);
    }

    @Test
    void validateAssemblesReceivedChunks() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("Hello"));
        requestObserver.onNext(chunk(" "));
        requestObserver.onNext(chunk("World"));
        InMemoryProcessingFile created = fileManager.lastCreatedFile();
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        assertEquals(3, fileManager.createdFiles().size(), "File manager should create the uploaded and both log files");

        assertArrayEquals("Hello World".getBytes(StandardCharsets.UTF_8), created.contents());
        assertTrue(created.isClosed(), "File should be closed once the request completes.");

        assertHasResponses(true, IlivalidatorFileType.LOG_FILE, IlivalidatorFileType.XTF_LOG_FILE);
    }

    @Test
    void validatePassesInfoOptionsAsArguments() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .setForceTypeValidation(true)
                        .setDisableAreaValidation(true)
                        .setDisableConstraintValidation(true)
                        .setAllObjectsAccessible(true)
                        .setMultiplicityOff(true)
                        .setSkipPolygonBuilding(true))
                .build());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");
        assertEquals(IlitoolsRunnerMock.Tool.ILIVALIDATOR, arguments.tool());

        List<String> args = arguments.args();
        assertTrue(args.contains("--log"), "The runner should write a text log file.");
        assertTrue(args.contains("--xtflog"), "The runner should write an XTF log file.");
        assertTrue(args.contains("--forceTypeValidation"));
        assertTrue(args.contains("--disableAreaValidation"));
        assertTrue(args.contains("--disableConstraintValidation"));
        assertTrue(args.contains("--allObjectsAccessible"));
        assertTrue(args.contains("--multiplicityOff"));
        assertTrue(args.contains("--skipPolygonBuilding"));

        assertHasResponses(true, IlivalidatorFileType.LOG_FILE, IlivalidatorFileType.XTF_LOG_FILE);
    }

    @Test
    void validateOmitsDisabledInfoOptions() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");
        assertEquals(IlitoolsRunnerMock.Tool.ILIVALIDATOR, arguments.tool());

        List<String> args = arguments.args();
        assertTrue(args.contains("--log"), "The runner should write a text log file.");
        assertTrue(args.contains("--xtflog"), "The runner should write an XTF log file.");
        assertFalse(args.contains("--forceTypeValidation"));
        assertFalse(args.contains("--disableAreaValidation"));
        assertFalse(args.contains("--disableConstraintValidation"));
        assertFalse(args.contains("--allObjectsAccessible"));
        assertFalse(args.contains("--multiplicityOff"));
        assertFalse(args.contains("--skipPolygonBuilding"));
        // The IlivalidatorService falls back to the default model dir if no model dirs are specified.
        assertArgumentWithValue(args, "--modeldir", "https://models.interlis.ch/");
        assertFalse(args.contains("--metaConfig"));
        assertFalse(args.contains("--refmapping"));
        assertFalse(args.contains("--scope"));

        assertHasResponses(true, IlivalidatorFileType.LOG_FILE, IlivalidatorFileType.XTF_LOG_FILE);
    }

    @Test
    void transferFileIsPassedAsLastArgument() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("data"));
        InMemoryProcessingFile transferFile = fileManager.lastCreatedFile();
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");

        List<String> args = arguments.args();
        String expected = transferFile.filePath().toAbsolutePath().toString();
        assertEquals(expected, args.getLast(), "The transfer file should be the last, positional argument.");
    }

    @Test
    void chunkBeforeInfoIsRejected() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(chunk("data"));

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertTrue(fileManager.createdFiles().isEmpty());
    }

    @Test
    void fileStartBeforeInfoIsRejected() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertTrue(fileManager.createdFiles().isEmpty());
    }

    @Test
    void nonTransferFileTypeIsRejected() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.LOG_FILE));

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertTrue(fileManager.createdFiles().isEmpty());
    }

    @Test
    void multipleTransferFilesAreRejected() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("first"));
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("second"));
        requestObserver.onCompleted();

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertNull(ilitoolsRunner.lastArguments(), "ilivalidator should not run when more than one transfer file is sent.");
    }

    @Test
    void repositoryArchiveIsReceivedAsZipFile() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.REPOSITORY_ARCHIVE));
        requestObserver.onNext(chunk("PK"));

        assertNull(responseObserver.error());
        InMemoryProcessingFile created = fileManager.lastCreatedFile();
        assertTrue(created.filePath().toString().endsWith(".zip"), "The archive should be stored as a zip file, but was " + created.filePath());
    }

    @Test
    void multipleRepositoryArchivesAreRejected() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("data"));
        requestObserver.onNext(fileStart(IlivalidatorFileType.REPOSITORY_ARCHIVE));
        requestObserver.onNext(chunk("first"));
        requestObserver.onNext(fileStart(IlivalidatorFileType.REPOSITORY_ARCHIVE));
        requestObserver.onNext(chunk("second"));
        requestObserver.onCompleted();

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertNull(ilitoolsRunner.lastArguments(), "ilivalidator should not run when more than one archive is sent.");
    }

    @Test
    void modelFileIsReceivedAsIliFile() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.MODEL_FILE));
        requestObserver.onNext(chunk("MODEL Example (en) = END Example."));

        assertNull(responseObserver.error());
        InMemoryProcessingFile created = fileManager.lastCreatedFile();
        String path = created.filePath().toString().replace('\\', '/');
        assertTrue(path.endsWith("models/file1.ili"), "The model should be stored as an ili file in the models subfolder, but was " + created.filePath());
    }

    @Test
    void multipleModelFilesAreAccepted() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("data"));
        requestObserver.onNext(fileStart(IlivalidatorFileType.MODEL_FILE));
        requestObserver.onNext(chunk("first model"));
        requestObserver.onNext(fileStart(IlivalidatorFileType.MODEL_FILE));
        requestObserver.onNext(chunk("second model"));
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        assertNotNull(ilitoolsRunner.lastArguments(), "The runner should have been invoked.");
        assertEquals(5, fileManager.createdFiles().size(), "File manager should create the transfer file, both model files and both log files");

        assertHasResponses(true, IlivalidatorFileType.LOG_FILE, IlivalidatorFileType.XTF_LOG_FILE);
    }

    @Test
    void modelFilesAreNotPassedAsArguments() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("data"));
        InMemoryProcessingFile transferFile = fileManager.lastCreatedFile();
        requestObserver.onNext(fileStart(IlivalidatorFileType.MODEL_FILE));
        requestObserver.onNext(chunk("model"));
        InMemoryProcessingFile modelFile = fileManager.lastCreatedFile();
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");

        List<String> args = arguments.args();
        assertEquals(transferFile.filePath().toAbsolutePath().toString(), args.getLast(), "The transfer file should stay the last, positional argument.");
        assertFalse(args.contains(modelFile.filePath().toAbsolutePath().toString()), "Model files work by lying in the session directory, not through arguments.");
    }

    @Test
    void itfTransferFileIsStoredWithItfExtension() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_ITF));
        requestObserver.onNext(chunk("SCNT"));

        assertNull(responseObserver.error());
        InMemoryProcessingFile created = fileManager.lastCreatedFile();
        assertTrue(created.filePath().toString().endsWith(".itf"), "An ITF transfer file should keep the itf extension, but was " + created.filePath());
    }

    @Test
    void mixedTransferFileTypesAreRejected() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("first"));
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_ITF));
        requestObserver.onNext(chunk("second"));
        requestObserver.onCompleted();

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertNull(ilitoolsRunner.lastArguments(), "The transfer file must be unique across both transfer file types.");
    }

    @Test
    void modelFileWithoutTransferFileIsRejected() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.MODEL_FILE));
        requestObserver.onNext(chunk("model"));
        requestObserver.onCompleted();

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        String description = Status.fromThrowable(responseObserver.error()).getDescription();
        assertNotNull(description);
        assertTrue(description.contains("transfer file"), "The request should fail on the missing transfer file, but was: " + description);
        assertNull(ilitoolsRunner.lastArguments(), "ilivalidator should not run without a transfer file.");
    }

    @Test
    void duplicateInfoIsRejected() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(info());

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
    }

    @Test
    void completingWithoutContentIsRejected() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onCompleted();

        assertNotNull(responseObserver.error());
        assertFalse(responseObserver.isCompleted());
        assertEquals(Status.Code.ABORTED, statusCodeOf(responseObserver.error()));
    }

    @Test
    void fileManagerFailureIsPropagated() {
        fileManager.failNextCreationWith(new IllegalStateException("disk full"));
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));

        assertNotNull(responseObserver.error());
        assertTrue(fileManager.createdFiles().isEmpty());
    }

    @Test
    void returnsBothLogsOnFailure() {
        ilitoolsRunner.failRunWith(new RuntimeException("validation failed"));
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        assertHasResponses(false, IlivalidatorFileType.LOG_FILE, IlivalidatorFileType.XTF_LOG_FILE);
    }

    @Test
    void abortsTheCallWhenTheToolTimesOut() {
        // Wrapped the way the services see the failure of a real run whose timeout elapsed.
        ilitoolsRunner.failRunWith(new CompletionException(new TimeoutException("Tool ILIVALIDATOR timed out.")));
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        assertThrows(ExecutionException.class, () -> responseObserver.completion().get(10, TimeUnit.SECONDS));
        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.ABORTED, statusCodeOf(responseObserver.error()));
        assertTrue(responseObserver.values().isEmpty(), "A timeout must not reach the client as a failed validation.");
    }

    @Test
    void validatePassesModelRepositoryOptionsAsArguments() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .addModelDirs("%ITF_DIR")
                        .addModelDirs("https://models.interlis.ch/")
                        .setMetaConfig("ilidata:DEFAULT"))
                .build());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("data"));
        InMemoryProcessingFile transferFile = fileManager.lastCreatedFile();
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");

        List<String> args = arguments.args();
        assertArgumentWithValue(args, "--modeldir", "%ITF_DIR;https://models.interlis.ch/");
        assertArgumentWithValue(args, "--metaConfig", "ilidata:DEFAULT");
        assertEquals(transferFile.filePath().toAbsolutePath().toString(), args.getLast(), "The transfer file should stay the last, positional argument.");

        assertHasResponses(true, IlivalidatorFileType.LOG_FILE, IlivalidatorFileType.XTF_LOG_FILE);
    }

    @Test
    void validatePassesReferenceDataOptionsAsArguments() {
        ilitoolsRunner.useDefaultVersion("1.15.0");
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .setRefMapping("ilidata:DMAV_RefData_Mapping")
                        .setScope("449"))
                .build());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("data"));
        InMemoryProcessingFile transferFile = fileManager.lastCreatedFile();
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");

        List<String> args = arguments.args();
        assertArgumentWithValue(args, "--refmapping", "ilidata:DMAV_RefData_Mapping");
        assertArgumentWithValue(args, "--scope", "449");
        assertEquals(transferFile.filePath().toAbsolutePath().toString(), args.getLast(), "The transfer file should stay the last, positional argument.");

        assertHasResponses(true, IlivalidatorFileType.LOG_FILE, IlivalidatorFileType.XTF_LOG_FILE);
    }

    @Test
    void invalidModelDirIsRejectedBeforeAnyFileIsReceived() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .addModelDirs("file:///etc/"))
                .build());

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertTrue(fileManager.createdFiles().isEmpty(), "No file should be created for a rejected request.");
        assertNull(ilitoolsRunner.lastArguments(), "ilivalidator should not run for a rejected request.");
    }

    @Test
    void placeholderOfOtherToolIsRejected() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .addModelDirs("%XTF_DIR"))
                .build());

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertNull(ilitoolsRunner.lastArguments(), "ilivalidator should not run for a rejected request.");
    }

    @Test
    void metaConfigFilePathIsRejected() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .setMetaConfig("/repositories/profile.toml"))
                .build());

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertNull(ilitoolsRunner.lastArguments(), "ilivalidator should not run for a rejected request.");
    }

    @Test
    void refMappingFilePathIsRejected() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .setRefMapping("/repositories/refdata_mapping.xtf"))
                .build());

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertNull(ilitoolsRunner.lastArguments(), "ilivalidator should not run for a rejected request.");
    }

    @Test
    void refMappingFileIsReceivedAsXtfFile() {
        ilitoolsRunner.useDefaultVersion("1.15.0");
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.REF_MAPPING_FILE));
        requestObserver.onNext(chunk("mapping"));

        assertNull(responseObserver.error());
        InMemoryProcessingFile created = fileManager.lastCreatedFile();
        assertTrue(created.filePath().toString().endsWith(".xtf"), "The mapping should be stored as an xtf file, but was " + created.filePath());
    }

    @Test
    void validatePassesTheRefMappingFileAsArgument() {
        ilitoolsRunner.useDefaultVersion("1.15.0");
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .setScope("449"))
                .build());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("data"));
        InMemoryProcessingFile transferFile = fileManager.lastCreatedFile();
        requestObserver.onNext(fileStart(IlivalidatorFileType.REF_MAPPING_FILE));
        requestObserver.onNext(chunk("mapping"));
        InMemoryProcessingFile mappingFile = fileManager.lastCreatedFile();
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");

        List<String> args = arguments.args();
        assertArgumentWithValue(args, "--refmapping", mappingFile.filePath().toAbsolutePath().toString());
        assertArgumentWithValue(args, "--scope", "449");
        assertEquals(transferFile.filePath().toAbsolutePath().toString(), args.getLast(), "The transfer file should stay the last, positional argument.");

        assertHasResponses(true, IlivalidatorFileType.LOG_FILE, IlivalidatorFileType.XTF_LOG_FILE);
    }

    @Test
    void refMappingFileIsRejectedTogetherWithRefMapping() {
        ilitoolsRunner.useDefaultVersion("1.15.0");
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .setRefMapping("ilidata:DMAV_RefData_Mapping"))
                .build());
        requestObserver.onNext(fileStart(IlivalidatorFileType.REF_MAPPING_FILE));

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        String description = Status.fromThrowable(responseObserver.error()).getDescription();
        assertNotNull(description);
        assertTrue(description.contains("refMapping") && description.contains("REF_MAPPING_FILE"), "The rejection should name both ways to send the mapping, but was: " + description);
        assertTrue(fileManager.createdFiles().isEmpty(), "No file should be created for a rejected mapping.");
        assertNull(ilitoolsRunner.lastArguments(), "ilivalidator should not run for a rejected request.");
    }

    @Test
    void multipleRefMappingFilesAreRejected() {
        ilitoolsRunner.useDefaultVersion("1.15.0");
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("data"));
        requestObserver.onNext(fileStart(IlivalidatorFileType.REF_MAPPING_FILE));
        requestObserver.onNext(chunk("first"));
        requestObserver.onNext(fileStart(IlivalidatorFileType.REF_MAPPING_FILE));
        requestObserver.onNext(chunk("second"));
        requestObserver.onCompleted();

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        String description = Status.fromThrowable(responseObserver.error()).getDescription();
        assertNotNull(description);
        assertTrue(description.contains("REF_MAPPING_FILE"), "The rejection should name the file type, but was: " + description);
        assertNull(ilitoolsRunner.lastArguments(), "ilivalidator should not run when more than one mapping is sent.");
    }

    @Test
    void refMappingFileIsRejectedForAnOlderRequestedVersion() {
        ilitoolsRunner.offerVersions("1.15.0", "1.14.4");
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .setToolVersion("1.14.4"))
                .build());
        requestObserver.onNext(fileStart(IlivalidatorFileType.REF_MAPPING_FILE));

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        String description = Status.fromThrowable(responseObserver.error()).getDescription();
        assertNotNull(description);
        assertTrue(description.contains("1.15.0") && description.contains("1.14.4"), "The rejection should name both versions, but was: " + description);
        assertTrue(fileManager.createdFiles().isEmpty(), "No file should be created for a rejected mapping.");
        assertNull(ilitoolsRunner.lastArguments(), "ilivalidator should not run for a rejected request.");
    }

    @Test
    void validatePassesAllReferenceDataFilesAsOneArgument() {
        ilitoolsRunner.useDefaultVersion("1.15.0");
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        // The tool loads the reference data of a mapping and the explicit files together (measured with 1.15.0).
        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .setRefMapping("ilidata:DMAV_RefData_Mapping"))
                .build());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("data"));
        InMemoryProcessingFile transferFile = fileManager.lastCreatedFile();
        requestObserver.onNext(fileStart(IlivalidatorFileType.REFERENCE_DATA_FILE));
        requestObserver.onNext(chunk("first catalog"));
        InMemoryProcessingFile firstCatalog = fileManager.lastCreatedFile();
        requestObserver.onNext(fileStart(IlivalidatorFileType.REFERENCE_DATA_FILE));
        requestObserver.onNext(chunk("second catalog"));
        InMemoryProcessingFile secondCatalog = fileManager.lastCreatedFile();
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        assertTrue(firstCatalog.filePath().toString().endsWith(".xtf"), "Reference data should be stored as an xtf file, but was " + firstCatalog.filePath());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");

        List<String> args = arguments.args();
        assertArgumentWithValue(args, "--refdata", firstCatalog.filePath().toAbsolutePath() + ";" + secondCatalog.filePath().toAbsolutePath());
        assertArgumentWithValue(args, "--refmapping", "ilidata:DMAV_RefData_Mapping");
        assertEquals(transferFile.filePath().toAbsolutePath().toString(), args.getLast(), "The transfer file should stay the last, positional argument.");

        assertHasResponses(true, IlivalidatorFileType.LOG_FILE, IlivalidatorFileType.XTF_LOG_FILE);
    }

    @Test
    void referenceDataIsNotPassedWithoutAFile() {
        ilitoolsRunner.useDefaultVersion("1.15.0");
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");
        assertFalse(arguments.args().contains("--refdata"), "Without a reference data file --refdata should not be passed.");
    }

    @Test
    void referenceDataFileIsRejectedForAnOlderRequestedVersion() {
        ilitoolsRunner.offerVersions("1.15.0", "1.14.4");
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .setToolVersion("1.14.4"))
                .build());
        requestObserver.onNext(fileStart(IlivalidatorFileType.REFERENCE_DATA_FILE));

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        String description = Status.fromThrowable(responseObserver.error()).getDescription();
        assertNotNull(description);
        assertTrue(description.contains("REFERENCE_DATA_FILE") && description.contains("1.14.4"), "The rejection should name the file type and the version, but was: " + description);
        assertTrue(fileManager.createdFiles().isEmpty(), "No file should be created for rejected reference data.");
        assertNull(ilitoolsRunner.lastArguments(), "ilivalidator should not run for a rejected request.");
    }

    @Test
    void pluginsAreNotPassedWithoutASelection() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");
        // Leaving the argument out is what keeps the tool on its own default, which points into the tool
        // installation and carries no plugin. Measured: the tool logs a plugin folder on every run, so its log
        // says nothing about whether a plugin was loaded.
        assertFalse(arguments.args().contains("--plugins"), "Without a selection no plugin directory may be passed.");

        assertHasResponses(true, IlivalidatorFileType.LOG_FILE, IlivalidatorFileType.XTF_LOG_FILE);
    }

    @Test
    void validatePassesAnOfferedRepositoryAsItsDirectory() throws IOException {
        Path repository = Files.createDirectory(repositoryRoot.resolve("dmav@0.1.1"));
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .addModelDirs("https://models.interlis.ch/")
                        .addModelDirs("%REPOSITORIES/dmav@0.1.1"))
                .build());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");
        // The tool does not know the placeholder, so it has to receive the directory itself.
        assertArgumentWithValue(arguments.args(), "--modeldir", "https://models.interlis.ch/;" + repository.toAbsolutePath());
    }

    @Test
    void repositoryThatIsNotOfferedIsRejected() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        // The repository directory of this test is empty, so no repository is on offer.
        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .addModelDirs("%REPOSITORIES/dmav@0.1.1"))
                .build());

        Throwable error = responseObserver.error();
        assertNotNull(error);
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(error));
        String description = String.valueOf(Status.fromThrowable(error).getDescription());
        assertTrue(description.contains("offered"), "The rejection should say that the repository is not offered, but was: " + description);
        assertTrue(fileManager.createdFiles().isEmpty(), "No file should be created for a rejected request.");
        assertNull(ilitoolsRunner.lastArguments(), "ilivalidator should not run for a rejected request.");
    }

    @Test
    void unknownPluginIsRejected() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        // The catalog directory of this test is empty, so no id is on offer.
        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .addPluginIds("geow-interlis-functions"))
                .build());

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertTrue(fileManager.createdFiles().isEmpty(), "No file should be created for a rejected request.");
        assertNull(ilitoolsRunner.lastArguments(), "ilivalidator should not run for a rejected request.");
    }

    @Test
    void returnsHealthyOnSuccess() {
        ilitoolsRunner.offerVersions("1.15.0", "1.14.4");

        assertEquals(HealthCheckResponse.ServingStatus.SERVING, service.getHealthStatus());

        // The default is always probed first; the per-call assertions below pin that first probe down the
        // same way the single-probe check used to, before the full probe order is checked separately.
        List<IlitoolsRunnerMock.Arguments> allArguments = ilitoolsRunner.allArguments();
        assertFalse(allArguments.isEmpty(), "The runner should have been invoked.");
        IlitoolsRunnerMock.Arguments arguments = allArguments.getFirst();
        assertEquals(IlitoolsRunnerMock.Tool.ILIVALIDATOR, arguments.tool());
        assertEquals(List.of("--version"), arguments.args());
        assertNotNull(arguments.timeout(), "The health check should use a timeout.");
        assertEquals("", arguments.toolVersion(), "The health check must probe the deployment default.");

        List<String> probedVersions = allArguments.stream().map(IlitoolsRunnerMock.Arguments::toolVersion).toList();
        assertEquals(List.of("", "1.14.4", "1.15.0"), probedVersions, "The health check must probe the default and every offered version.");
    }

    @Test
    void returnsUnhealthyOnError() {
        ilitoolsRunner.failRunWith(new RuntimeException("process failed"));
        assertEquals(HealthCheckResponse.ServingStatus.NOT_SERVING, service.getHealthStatus());

        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");
        assertEquals(IlitoolsRunnerMock.Tool.ILIVALIDATOR, arguments.tool());
        assertEquals(List.of("--version"), arguments.args());
        assertNotNull(arguments.timeout(), "The health check should use a timeout.");
        assertEquals("", arguments.toolVersion(), "The health check must probe the deployment default.");
    }

    @Test
    void unknownToolVersionIsRejected() {
        ilitoolsRunner.offerVersions("1.15.0");
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .setToolVersion("1.0.0"))
                .build());

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertTrue(fileManager.createdFiles().isEmpty(), "No file should be created for a rejected request.");
        assertNull(ilitoolsRunner.lastArguments(), "ilivalidator should not run for a rejected request.");
    }

    @Test
    void toolVersionWithoutAnyOfferedVersionIsAServerFault() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        // The mock offers no versions, mirroring a missing or unreadable tool home. That is a deployment
        // fault, so the client must see ABORTED and not an INVALID_ARGUMENT it cannot fix.
        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .setToolVersion("1.15.0"))
                .build());

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.ABORTED, statusCodeOf(responseObserver.error()));
        assertTrue(fileManager.createdFiles().isEmpty(), "No file should be created for a rejected request.");
        assertNull(ilitoolsRunner.lastArguments(), "ilivalidator should not run for a rejected request.");
    }

    @Test
    void requestedToolVersionIsPassedToTheRunner() {
        ilitoolsRunner.offerVersions("1.15.0", "1.14.4");
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .setToolVersion("1.14.4"))
                .build());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");
        assertEquals("1.14.4", arguments.toolVersion());
        // The version selects the jar, it is not a tool option.
        assertFalse(arguments.args().contains("1.14.4"), "The version must not appear in the CLI arguments.");
        assertEquals(IlitoolsRunnerMock.Tool.ILIVALIDATOR, ilitoolsRunner.versionsQueriedFor(), "The service must consult its own tool's versions.");

        assertHasResponses(true, IlivalidatorFileType.LOG_FILE, IlivalidatorFileType.XTF_LOG_FILE);
    }

    @Test
    void referenceDataOptionsAreRejectedForAnOlderRequestedVersion() {
        ilitoolsRunner.offerVersions("1.15.0", "1.14.4");
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .setToolVersion("1.14.4")
                        .setScope("449"))
                .build());

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        String description = Status.fromThrowable(responseObserver.error()).getDescription();
        assertNotNull(description);
        assertTrue(description.contains("1.15.0") && description.contains("1.14.4"), "The rejection should name both versions, but was: " + description);
        assertTrue(fileManager.createdFiles().isEmpty(), "No file should be created for a rejected request.");
        assertNull(ilitoolsRunner.lastArguments(), "ilivalidator should not run for a rejected request.");
    }

    @Test
    void referenceDataOptionsAreRejectedForAnOlderDefaultVersion() {
        ilitoolsRunner.useDefaultVersion("1.14.4");
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .setRefMapping("ilidata:DMAV_RefData_Mapping"))
                .build());

        assertNotNull(responseObserver.error());
        assertEquals(Status.Code.INVALID_ARGUMENT, statusCodeOf(responseObserver.error()));
        assertNull(ilitoolsRunner.lastArguments(), "ilivalidator should not run for a rejected request.");
    }

    @Test
    void referenceDataOptionsAcceptABuildOfANewerVersion() {
        ilitoolsRunner.offerVersions("1.15.0", "1.15.1-INTERNAL-GEOWERKSTATT-SNAPSHOT");
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder()
                        .setToolVersion("1.15.1-INTERNAL-GEOWERKSTATT-SNAPSHOT")
                        .setScope("449"))
                .build());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");
        assertArgumentWithValue(arguments.args(), "--scope", "449");
    }

    @Test
    void emptyToolVersionRunsTheDefault() {
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
        requestObserver.onNext(chunk("data"));
        requestObserver.onCompleted();

        assertNull(responseObserver.error());
        IlitoolsRunnerMock.Arguments arguments = ilitoolsRunner.lastArguments();
        assertNotNull(arguments, "The runner should have been invoked.");
        assertEquals("", arguments.toolVersion(), "Without a selection the deployment default must run.");

        assertHasResponses(true, IlivalidatorFileType.LOG_FILE, IlivalidatorFileType.XTF_LOG_FILE);
    }

    @Test
    void clientCancellationCancelsToolRun() throws Exception {
        ilitoolsRunner.holdNextRun();
        StreamObserver<ValidateRequest> requestObserver = service.validate(responseObserver);

        requestObserver.onNext(info());
        requestObserver.onNext(fileStart(IlivalidatorFileType.TRANSFER_FILE_XTF));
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

    void assertHasResponses(boolean success, IlivalidatorFileType... expectedFiles) {
        assertDoesNotThrow(() -> responseObserver.completion().get(10, TimeUnit.SECONDS));

        List<ValidateResponse> responses = responseObserver.values();
        int expectedResponseCount = expectedFiles.length + 1; // include status response
        assertEquals(expectedResponseCount, responses.size(), "Unexpected number of responses.");
        assertEquals(ValidateResponse.PayloadCase.STATUS, responses.getFirst().getPayloadCase(), "First response should be status.");
        assertEquals(success, responses.getFirst().getStatus().getSuccess(), "Unexpected success status in response.");

        for (int i = 0; i < expectedFiles.length; i++) {
            ValidateResponse response = responses.get(i + 1);
            assertEquals(ValidateResponse.PayloadCase.FILESTART, response.getPayloadCase(), "Expected file start response at index " + (i + 1));
            assertEquals(expectedFiles[i], response.getFileStart().getType(), "Unexpected file type at index " + (i + 1));
            // the mocks do not provide any file content (chunks)
        }
    }

    private static void assertArgumentWithValue(List<String> args, String name, String value) {
        int index = args.indexOf(name);
        assertTrue(index >= 0, "Expected argument " + name + " to be present.");
        assertTrue(index + 1 < args.size(), "Expected a value after " + name + ".");
        assertEquals(value, args.get(index + 1), "Unexpected value for " + name + ".");
    }

    private static Status.Code statusCodeOf(Throwable error) {
        Status status = Status.fromThrowable(error);
        return status.getCode();
    }

    private static ValidateRequest info() {
        return ValidateRequest.newBuilder()
                .setInfo(ValidateRequestInfo.newBuilder())
                .build();
    }

    private static ValidateRequest fileStart(IlivalidatorFileType fileType) {
        return ValidateRequest.newBuilder()
                .setFileStart(IlivalidatorFileStart.newBuilder()
                        .setType(fileType))
                .build();
    }

    private static ValidateRequest chunk(String content) {
        return ValidateRequest.newBuilder()
                .setChunk(ByteString.copyFromUtf8(content))
                .build();
    }
}
