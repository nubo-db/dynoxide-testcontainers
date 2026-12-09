package dev.dynoxide.testcontainers;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.Volume;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import org.testcontainers.utility.ResourceReaper;
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.DynamoDbException;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ResourceNotFoundException;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

import java.time.Duration;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DynoxideContainerTest {

    @Test
    void sdkRoundTripAgainstTheRealImage() {
        try (DynoxideContainer dynoxide = new DynoxideContainer()) {
            dynoxide.start();
            assertThat(dynoxide.getEndpoint()).startsWith("http://");

            try (DynamoDbClient client = clientFor(dynoxide)) {
                createTable(client, "Users");
                client.putItem(r -> r.tableName("Users").item(item("u1", "Ada")));

                Map<String, AttributeValue> got = client
                        .getItem(r -> r.tableName("Users").key(key("u1")))
                        .item();
                assertThat(got.get("name").s()).isEqualTo("Ada");
            }
        }
    }

    @Test
    void readyInAboutTheTimeTheBinaryTakesToBoot() {
        // Guards against a slower wait being swapped in, such as a log wait, or a healthcheck wait
        // on a Docker Engine older than 25.0, which ignores the image's fast start interval and
        // probes at the 30-second interval. The bound is loose so a slow runner still passes.
        try (DynoxideContainer dynoxide = new DynoxideContainer()) {
            long started = System.nanoTime();
            dynoxide.start();
            Duration took = Duration.ofNanos(System.nanoTime() - started);
            assertThat(took).isLessThan(Duration.ofSeconds(10));
        }
    }

    @Test
    void dbPathOnAVolumeOutlivesTheContainer() {
        String volume = "dynoxide-tc-test-" + UUID.randomUUID();
        // Labelled for this Testcontainers session, so Ryuk removes the volume even if the JVM
        // dies before the finally block runs.
        Map<String, String> labels = new java.util.HashMap<>(DockerClientFactory.DEFAULT_LABELS);
        labels.putAll(ResourceReaper.instance().getLabels());
        DockerClient docker = DockerClientFactory.instance().client();
        docker.createVolumeCmd().withName(volume).withLabels(labels).exec();
        try {
            try (DynoxideContainer first = persistentContainer(volume)) {
                first.start();
                try (DynamoDbClient client = clientFor(first)) {
                    createTable(client, "Kept");
                    client.putItem(r -> r.tableName("Kept").item(item("k1", "still here")));
                }
            }

            try (DynoxideContainer second = persistentContainer(volume)) {
                second.start();
                try (DynamoDbClient client = clientFor(second)) {
                    Map<String, AttributeValue> got = client
                            .getItem(r -> r.tableName("Kept").key(key("k1")))
                            .item();
                    assertThat(got.get("name").s()).isEqualTo("still here");
                }
            }
        } finally {
            try {
                docker.removeVolumeCmd(volume).exec();
            } catch (RuntimeException e) {
                // Don't let a failed clean-up hide the test's own failure. Ryuk gets it later.
                System.err.println("Could not remove test volume " + volume + ": " + e.getMessage());
            }
        }
    }

    @Test
    void schemaCreatesTablesAtStartup() {
        try (DynoxideContainer dynoxide = new DynoxideContainer()
                .withSchema(MountableFile.forClasspathResource("schema.json"))) {
            dynoxide.start();
            try (DynamoDbClient client = clientFor(dynoxide)) {
                assertThat(client.listTables().tableNames()).containsExactly("Preloaded");
                client.putItem(r -> r.tableName("Preloaded").item(item("p1", "ready")));
            }
        }
    }

    @Test
    void startingTheSameContainerTwiceDoesNotRepeatTheFlags() {
        try (DynoxideContainer dynoxide = new DynoxideContainer()
                .withSchema(MountableFile.forClasspathResource("schema.json"))) {
            dynoxide.start();
            dynoxide.stop();
            dynoxide.start();
            assertThat(dynoxide.getCommandParts())
                    .containsExactly("serve", "--host", "0.0.0.0", "--port", "8000",
                            "--schema", "/schema/dynoxide-schema.json");
        }
    }

    @Test
    void aCustomCommandIsKeptAndTheModuleFlagsAreAddedToIt() {
        try (DynoxideContainer dynoxide = new DynoxideContainer()
                .withCommand("serve", "--host", "0.0.0.0", "--port", "8000", "--strict-timing")
                .withSchema(MountableFile.forClasspathResource("schema.json"))) {
            dynoxide.start();
            try (DynamoDbClient client = clientFor(dynoxide)) {
                assertThat(client.listTables().tableNames()).containsExactly("Preloaded");
                // With --strict-timing a new table stays CREATING until it is described, and
                // DynamoDB refuses writes to it meanwhile. Without the flag the put succeeds.
                createTable(client, "Timed");
                assertThatThrownBy(() -> client.putItem(r -> r.tableName("Timed").item(item("t1", "early"))))
                        .isInstanceOf(ResourceNotFoundException.class);
            }
        }
    }

    @Test
    void anUnrelatedImageIsRefusedByName() {
        assertThatThrownBy(() -> new DynoxideContainer("amazon/dynamodb-local:2.6.0"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ghcr.io/nubo-db/dynoxide");
    }

    @Test
    void aDeclaredSubstituteIsAccepted() {
        DockerImageName mirror = DockerImageName.parse("registry.example.com/dynoxide:1.9.1")
                .asCompatibleSubstituteFor("ghcr.io/nubo-db/dynoxide");
        new DynoxideContainer(mirror).close();
    }

    @Test
    void aClientWithNoCredentialsGetsALegibleError() {
        try (DynoxideContainer dynoxide = new DynoxideContainer()) {
            dynoxide.start();
            try (DynamoDbClient client = clientFor(dynoxide, AnonymousCredentialsProvider.create())) {
                assertThatThrownBy(client::listTables)
                        .isInstanceOf(DynamoDbException.class)
                        .satisfies(e -> assertThat(((DynamoDbException) e).awsErrorDetails().errorCode())
                                .isEqualTo("MissingAuthenticationTokenException"));
            }
        }
    }

    @Test
    void twoContainersDoNotShareTables() {
        try (DynoxideContainer a = new DynoxideContainer(); DynoxideContainer b = new DynoxideContainer()) {
            a.start();
            b.start();
            assertThat(a.getMappedPort(DynoxideContainer.DYNAMODB_PORT))
                    .isNotEqualTo(b.getMappedPort(DynoxideContainer.DYNAMODB_PORT));

            try (DynamoDbClient clientA = clientFor(a); DynamoDbClient clientB = clientFor(b)) {
                createTable(clientA, "OnlyInA");
                assertThat(clientB.listTables().tableNames()).isEmpty();
            }
        }
    }

    private static DynoxideContainer persistentContainer(String volume) {
        return new DynoxideContainer()
                .withDbPath("/data/dynoxide.db")
                .withCreateContainerCmdModifier(cmd -> cmd.getHostConfig()
                        .withBinds(new Bind(volume, new Volume("/data"))));
    }

    private static DynamoDbClient clientFor(DynoxideContainer dynoxide) {
        return clientFor(dynoxide, StaticCredentialsProvider.create(
                AwsBasicCredentials.create(dynoxide.getAccessKey(), dynoxide.getSecretKey())));
    }

    private static DynamoDbClient clientFor(DynoxideContainer dynoxide, AwsCredentialsProvider credentials) {
        return DynamoDbClient.builder()
                .endpointOverride(dynoxide.getEndpointUri())
                .region(Region.of(dynoxide.getRegion()))
                .credentialsProvider(credentials)
                .httpClient(UrlConnectionHttpClient.create())
                .build();
    }

    private static void createTable(DynamoDbClient client, String name) {
        client.createTable(r -> r
                .tableName(name)
                .attributeDefinitions(AttributeDefinition.builder()
                        .attributeName("pk").attributeType(ScalarAttributeType.S).build())
                .keySchema(KeySchemaElement.builder().attributeName("pk").keyType(KeyType.HASH).build())
                .billingMode(BillingMode.PAY_PER_REQUEST));
    }

    private static Map<String, AttributeValue> key(String pk) {
        return Collections.singletonMap("pk", AttributeValue.fromS(pk));
    }

    private static Map<String, AttributeValue> item(String pk, String name) {
        Map<String, AttributeValue> item = new java.util.HashMap<>(key(pk));
        item.put("name", AttributeValue.fromS(name));
        return item;
    }
}
