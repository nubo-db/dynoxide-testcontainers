package dev.dynoxide.testcontainers;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/**
 * A Testcontainers container running <a href="https://dynoxide.dev">Dynoxide</a>, a
 * DynamoDB-compatible engine.
 *
 * <pre>{@code
 * try (DynoxideContainer dynoxide = new DynoxideContainer()) {
 *     dynoxide.start();
 *     DynamoDbClient client = DynamoDbClient.builder()
 *         .endpointOverride(dynoxide.getEndpointUri())
 *         .region(Region.of(dynoxide.getRegion()))
 *         .credentialsProvider(StaticCredentialsProvider.create(
 *             AwsBasicCredentials.create(dynoxide.getAccessKey(), dynoxide.getSecretKey())))
 *         .build();
 * }
 * }</pre>
 *
 * <p>The container is ready when {@code GET /} answers 200, which Dynoxide only does once the
 * engine will serve requests. Data lives in memory unless {@link #withDbPath(String)} is set.
 */
public class DynoxideContainer extends GenericContainer<DynoxideContainer> {

    /** The image this module drives. Use {@link #DynoxideContainer(DockerImageName)} for a mirror. */
    public static final DockerImageName DEFAULT_IMAGE_NAME =
            DockerImageName.parse("ghcr.io/nubo-db/dynoxide");

    /** The Dynoxide release this version of the module was tested against. */
    public static final String DEFAULT_TAG = "1.9.0";

    /** The port Dynoxide's DynamoDB API listens on inside the container. */
    public static final int DYNAMODB_PORT = 8000;

    private static final String REGION = "us-east-1";
    private static final String ACCESS_KEY = "dynoxide";
    private static final String SECRET_KEY = "dynoxide";
    private static final String SCHEMA_PATH = "/schema/dynoxide-schema.json";

    private String dbPath;
    private boolean hasSchema;

    /** Runs {@code ghcr.io/nubo-db/dynoxide} at {@link #DEFAULT_TAG}. */
    public DynoxideContainer() {
        this(DEFAULT_IMAGE_NAME.withTag(DEFAULT_TAG));
    }

    /**
     * Runs the given image, such as {@code "ghcr.io/nubo-db/dynoxide:1.9.0"}.
     *
     * @param dockerImageName a Dynoxide image
     */
    public DynoxideContainer(String dockerImageName) {
        this(DockerImageName.parse(dockerImageName));
    }

    /**
     * Runs the given image. An image from a mirror or private registry must be declared with
     * {@code DockerImageName.parse("my.registry/dynoxide:1.9.0").asCompatibleSubstituteFor("ghcr.io/nubo-db/dynoxide")}.
     *
     * @param dockerImageName a Dynoxide image
     */
    public DynoxideContainer(DockerImageName dockerImageName) {
        super(dockerImageName);
        dockerImageName.assertCompatibleWith(DEFAULT_IMAGE_NAME);
        withExposedPorts(DYNAMODB_PORT);
        waitingFor(Wait.forHttp("/").forPort(DYNAMODB_PORT).forStatusCode(200));
    }

    /**
     * Stores data in a SQLite file at this path inside the container instead of in memory. Mount
     * a volume or host directory at the file's directory to keep the data after the container
     * is removed.
     *
     * @param pathInContainer for example {@code /data/dynoxide.db}
     * @return this container
     */
    public DynoxideContainer withDbPath(String pathInContainer) {
        this.dbPath = pathInContainer;
        return this;
    }

    /**
     * Creates tables at startup from a schema file, the output of
     * {@code aws dynamodb describe-table}. Tables from a schema are ready as soon as the
     * container is.
     *
     * @param schema the schema file, for example {@code MountableFile.forClasspathResource("schema.json")}
     * @return this container
     */
    public DynoxideContainer withSchema(MountableFile schema) {
        withCopyFileToContainer(schema, SCHEMA_PATH);
        this.hasSchema = true;
        return this;
    }

    @Override
    protected void configure() {
        List<String> command = new ArrayList<>();
        command.add("serve");
        command.add("--host");
        command.add("0.0.0.0");
        command.add("--port");
        command.add(String.valueOf(DYNAMODB_PORT));
        if (dbPath != null) {
            command.add("--db-path");
            command.add(dbPath);
        }
        if (hasSchema) {
            command.add("--schema");
            command.add(SCHEMA_PATH);
        }
        setCommand(command.toArray(new String[0]));
    }

    /**
     * The DynamoDB endpoint as seen from the test, for example {@code http://localhost:32768}.
     *
     * @return the endpoint URL
     */
    public String getEndpoint() {
        return "http://" + getHost() + ":" + getMappedPort(DYNAMODB_PORT);
    }

    /**
     * The endpoint as a {@link URI}, ready for an AWS SDK's {@code endpointOverride}.
     *
     * @return the endpoint URI
     */
    public URI getEndpointUri() {
        return URI.create(getEndpoint());
    }

    /**
     * The region Dynoxide reports. Data is not partitioned by region, so a client may use any
     * region, but this one matches what the server says about itself.
     *
     * @return {@code us-east-1}
     */
    public String getRegion() {
        return REGION;
    }

    /**
     * An access key to give the SDK. Dynoxide refuses requests with no {@code Authorization}
     * header but never checks the signature, so any non-empty pair works.
     *
     * @return a dummy access key
     */
    public String getAccessKey() {
        return ACCESS_KEY;
    }

    /**
     * The secret key paired with {@link #getAccessKey()}.
     *
     * @return a dummy secret key
     */
    public String getSecretKey() {
        return SECRET_KEY;
    }
}
