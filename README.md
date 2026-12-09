# Dynoxide Testcontainers modules

[Testcontainers](https://testcontainers.com) modules for [Dynoxide](https://dynoxide.dev), a DynamoDB-compatible engine written in Rust. The image is a download of about 5 MB and the server is ready in milliseconds, so a fresh database per test class costs very little.

Java is the only module so far. Other languages can use a plain container with the recipe in [Dynoxide's Testcontainers guide](https://github.com/nubo-db/dynoxide/blob/main/docs/testcontainers.md), and Node, Python and PHP can start Dynoxide without Docker at all.

## Java

```xml
<dependency>
    <groupId>dev.dynoxide</groupId>
    <artifactId>dynoxide-testcontainers</artifactId>
    <version>1.0.1</version>
    <scope>test</scope>
</dependency>
```

```java
try (DynoxideContainer dynoxide = new DynoxideContainer()) {
    dynoxide.start();

    DynamoDbClient client = DynamoDbClient.builder()
        .endpointOverride(dynoxide.getEndpointUri())
        .region(Region.of(dynoxide.getRegion()))
        .credentialsProvider(StaticCredentialsProvider.create(
            AwsBasicCredentials.create(dynoxide.getAccessKey(), dynoxide.getSecretKey())))
        .build();
}
```

The module has no AWS SDK dependency. It hands back an endpoint, a region and a credential pair, and you build whichever client you already use. It runs on Java 8 and later, like Testcontainers itself.

### Options

| Method | What it does |
|---|---|
| `new DynoxideContainer()` | Runs `ghcr.io/nubo-db/dynoxide` at the tag this release was tested against (`DynoxideContainer.DEFAULT_TAG`) |
| `new DynoxideContainer("ghcr.io/nubo-db/dynoxide:1.9.1")` | Runs a tag of your choosing |
| `withSchema(MountableFile)` | Creates tables at startup from `aws dynamodb describe-table` output |
| `withDbPath("/data/dynoxide.db")` | Keeps data in a SQLite file rather than in memory. Mount a volume at `/data` to keep it after the container goes |
| `withCommand("serve", "--host", "0.0.0.0", "--port", "8000", "--strict-timing")` | Passes other `serve` flags. Keep the host and port as shown, and leave out `--db-path` and `--schema`: the module adds those itself, and passing them twice stops the server starting |
| `withReuse(true)` | The usual Testcontainers reuse, if you have it switched on |

An image from a mirror or private registry needs declaring as a substitute, or the constructor refuses it:

```java
DockerImageName mirror = DockerImageName.parse("registry.example.com/dynoxide:1.9.1")
    .asCompatibleSubstituteFor("ghcr.io/nubo-db/dynoxide");
new DynoxideContainer(mirror);
```

### Things that differ from DynamoDB Local

- **Credentials.** Dynoxide refuses a request with no `Authorization` header (`MissingAuthenticationTokenException`) but never checks the signature. A client with no credentials configured hits that error, which is why the module hands you a dummy pair.
- **No `sharedDb`.** DynamoDB Local splits data by access key and region. Dynoxide doesn't, so every client talking to one container sees the same tables.
- **Readiness.** The module waits for `GET /` to return 200, which Dynoxide only answers once the engine will serve requests. DynamoDB Local answers 400 there.
- **The DynamoDB modules for other languages can't run this image.** Each expects DynamoDB Local: Go starts it with `java -jar DynamoDBLocal.jar`, .NET waits for that 400, and Rust waits for a log line only DynamoDB Local prints.

## Versioning

Each module has its own version and its own tag prefix (`java/v1.0.0`). They don't follow Dynoxide's version number. A module release pins the Dynoxide tag it was tested against, and a new Dynoxide release gets a module release when the pin moves. Pass your own tag to the constructor to run a newer or older Dynoxide.

## Releasing the Java module

1. Set the version in `java/pom.xml` in a pull request, and update `DEFAULT_TAG` if the pinned Dynoxide moves.
2. After it merges, push a `java/vX.Y.Z` tag matching the pom.
3. The release workflow checks the tag against the pom, runs the tests, signs, and publishes to Maven Central. It runs in the `production-publish` environment, which needs approving.

Publishing can't be undone, and Central publishes an upload even if the workflow times out while waiting for it. Before re-running a failed release, check the deployment in the [Central Portal](https://central.sonatype.com/publishing/deployments): if the version is already published, bump it rather than re-running, and drop a deployment that failed validation by hand.

It needs four secrets on that environment: `MAVEN_CENTRAL_USERNAME` and `MAVEN_CENTRAL_PASSWORD` (a Central Portal user token), `MAVEN_GPG_KEY` (an ASCII-armoured private key) and `MAVEN_GPG_PASSPHRASE`.

## Developing

```sh
cd java
./mvnw verify
```

The tests start the real published image, so they need Docker.

## Licence

Dual-licensed under [MIT](LICENSE-MIT) or [Apache 2.0](LICENSE-APACHE), at your option. See [NOTICE](NOTICE) for trademarks.
