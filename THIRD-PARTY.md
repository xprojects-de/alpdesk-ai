# Third-party libraries and their licenses

Zirmo itself is under the [MIT license](LICENSE). The released jar, the container image and the frontend bundle
include the libraries listed below; their licenses continue to apply to their part. None of them is a strong copyleft
license that extends to the project's own code: the copyleft ones are weak copyleft (LGPL, MPL, CDDL, EPL), used as
unmodified libraries, or offer a permissive option.

The licenses were read out of the resolved artifacts - POM metadata, `Bundle-License` in the jar manifests,
`META-INF/LICENSE` files and source headers for the backend, the `license` field of each installed package for the
frontend - not assumed. As of: backend `runtimeClasspath` and frontend `dependencies` of 23 October 2026, the AWS SDK and MSAL added 29 October 2026, Tika 4's
libraries 6 November 2026, langchain4j's Bedrock module with the SDK's Bedrock and Netty clients 8 November 2026, Nimbus' OAuth SDK with its libraries 9 November 2026, Micronaut 5.2.6, the A2A SDK 1.5.1, MSAL 1.26.1 and openhtmltopdf 1.1.113 12 November 2026, the AWS SDK's modules on one version (2.57.3) 13 November 2026, Micronaut 5.2.8, langchain4j 1.24.0 (Jackson 2.23), the AWS SDK 2.59.9, langgraph4j 1.9.10, openhtmltopdf 1.1.117 and Angular 22.3 25 November 2026, langchain4j 1.24.1, the AWS SDK 2.59.16, langgraph4j 1.9.11, Nimbus' OAuth SDK 11.39.1 and marked 18.4 3 December 2026, Micronaut 5.2.9, the AWS SDK 2.60.1, langgraph4j 1.9.12, openhtmltopdf 1.2.4, Angular 22.3.2 and the sandbox's Pillow 13.0.0, pandas 3.1.2, Starlette 1.10.0, uvicorn 0.56.0, ONNX Runtime 1.32.0 and OpenCV 5.1.0 8 December 2026 (no new library, no new license), Micronaut 5.2.10, langchain4j 1.25.0, the AWS SDK 2.61.4, langgraph4j 1.9.15, MINA SSHD 2.21.0, openhtmltopdf 1.2.9, Angular 22.3.4 and the sandbox's python-dateutil 4.0.0 (tzdata instead of six), Starlette 1.11.2 and uvicorn 0.58.0, with python-docx, python-pptx, lxml, XlsxWriter and typing_extensions new in the sandbox 21 December 2026.

## Backend (Java, shipped in the jar)

### Apache License 2.0

Most of the stack. Apache-2.0 asks for the license and the NOTICE contents to be passed on - this file together with
[`NOTICE`](NOTICE) does that.

| Component | Role |
|---|---|
| `io.micronaut*:*` (core, http, data, security, serde, sql, flyway, reactor, jsonschema, mcp) | Application framework, MCP server and client |
| `dev.langchain4j:*` (core, anthropic, open-ai, google-ai-gemini, ollama, bedrock, reactive-streaming, http-client, pgvector, web-search-engine-tavily) | AI provider clients, vector store, the chat's web search |
| `org.apache.tika:*` (core and parser modules) | Text extraction from documents |
| `org.apache.poi:*`, `org.apache.xmlbeans:xmlbeans` | Office formats |
| `org.apache.pdfbox:*` (pdfbox, fontbox, pdfbox-io, xmpbox, pdfbox-tools, jbig2-imageio), `de.rototor.pdfbox:graphics2d` | PDF reading and rendering |
| `org.apache.commons:*`, `commons-io`, `commons-codec`, `commons-logging` | Utilities |
| `org.apache.james:apache-mime4j-*`, `org.apache.opennlp:opennlp-tools`, `org.apache.logging.log4j:log4j-api`, `log4j-to-slf4j` | Tika's parsing, Log4j bridge |
| `org.flywaydb:flyway-core`, `flyway-database-postgresql` (Community edition) | Database migrations |
| `org.apache.sshd:sshd-core`, `sshd-common`, `sshd-sftp` (Apache MINA SSHD) | SFTP to the tenants' file stores |
| `commons-net:commons-net` | FTPS to the tenants' file stores |
| `software.amazon.awssdk:*` (AWS SDK for Java 2: s3, bedrockruntime, bedrock, url-connection-client, netty-nio-client and their modules), `software.amazon.eventstream:eventstream` | S3 to the tenants' file stores, Amazon Bedrock's models |
| `io.netty:*`, `io.netty.contrib:netty-codec-multipart-core` | Network layer of the HTTP server |
| `com.fasterxml.jackson.core:*`, `tools.jackson.*` | JSON, YAML |
| `com.nimbusds:nimbus-jose-jwt` | JWT |
| `com.nimbusds:oauth2-oidc-sdk`, `com.nimbusds:content-type`, `com.nimbusds:lang-tag`, `net.minidev:json-smart`, `net.minidev:accessors-smart`, `com.github.stephenc.jcip:jcip-annotations` | The OAuth messages of a connected software's sign-in (built and parsed only) |
| `org.a2aproject.sdk:*` 1.5.1.Final (a2a-java-sdk-spec, -spec-grpc, -common, -jsonrpc-common, -server-common, -transport-jsonrpc, -client, -client-transport-spi, -client-transport-jsonrpc, -http-client) | A2A both ways (the official A2A Java SDK) |
| `com.google.code.gson:gson` 2.15.0, `com.google.api.grpc:proto-google-common-protos` 2.71.0, `jakarta.enterprise:jakarta.enterprise.cdi-api` 4.1.0 | The A2A SDK's JSON, its protobuf types and annotations |
| `com.zaxxer:HikariCP`, `com.zaxxer:SparseBitSet`, `io.projectreactor:reactor-core`, `io.smallrye.reactive:mutiny-zero`, `com.networknt:json-schema-validator`, `com.ethlo.time:itu`, `org.snakeyaml:snakeyaml-engine` | Runtime support |
| `org.jspecify:jspecify`, `jakarta.inject:jakarta.inject-api`, `jakarta.validation:jakarta.validation-api`, `org.jetbrains:annotations`, `info.picocli:picocli` | Standard APIs and annotations |
| `com.drewnoakes:metadata-extractor`, `com.epam:parso`, `com.pff:java-libpst`, `com.healthmarketscience.jackcess:jackcess`, `jackcess-encrypt`, `com.rometools:rome`, `rome-utils`, `org.gagravarr:vorbis-java-core`, `org.netpreserve:jwarc` | Dependencies of Tika's parsers |

### MIT and similar

| Component | License | Role |
|---|---|---|
| `io.modelcontextprotocol.sdk:mcp-core` | MIT | MCP Java SDK |
| `com.microsoft.azure:msal4j`, `com.azure:azure-json` | MIT | The token of a SharePoint store's app registration (Microsoft Authentication Library) |
| `com.pgvector:pgvector` | MIT | pgvector types for JDBC |
| `org.slf4j:slf4j-api`, `jcl-over-slf4j` | MIT | Logging API |
| `org.jsoup:jsoup` | MIT | HTML clean-up |
| `org.bsc.langgraph4j:langgraph4j-core`, `langgraph4j-postgres-saver`, `org.bsc.async:async-generator` | MIT | The engine of scheduled tasks and its checkpoints |
| `com.knuddels:jtokkit`, `com.googlecode.plist:dd-plist`, `org.checkerframework:checker-qual`, `org.brotli:dec` | MIT | Tokenizer and support libraries |
| `org.reactivestreams:reactive-streams` | MIT-0 | Reactive Streams API |
| `org.bouncycastle:bcprov-jdk18on`, `bcpkix`, `bcutil`, `bcjmail` | Bouncy Castle Licence (MIT-style) | Cryptography for Tika |
| `org.tukaani:xz` | 0BSD | Compression |
| `org.jdom:jdom2` | JDOM licence (Apache-1.1-style) | XML for Tika |

### BSD

| Component | License | Role |
|---|---|---|
| `org.postgresql:postgresql` (with the shaded `com.ongres.scram`, `stringprep`) | BSD-2-Clause | PostgreSQL JDBC driver |
| `com.google.protobuf:protobuf-java` | BSD-3-Clause | The A2A SDK's wire format (generated from the specification's protobuf) |
| `com.vladsch.flexmark:*` | BSD-2-Clause | Markdown |
| `org.commonmark:commonmark`, `commonmark-ext-gfm-tables`, `commonmark-ext-gfm-strikethrough` | BSD-2-Clause | Markdown for Tika's parsers |
| `com.adobe.xmp:xmpcore`, `org.ow2.asm:asm`, `com.github.virtuald:curvesapi`, `org.tallison:jmatio`, `com.github.jai-imageio:jai-imageio-core` | BSD-3-Clause | Dependencies of Tika and POI |
| `jakarta.activation:jakarta.activation-api`, `org.eclipse.angus:angus-activation` | EDL-1.0 (BSD-3-Clause) | Jakarta Activation |

### Weak copyleft and dual licenses

These are used as unmodified libraries. Where a component offers a choice, the option named applies here; the others
are not used and so do not extend to the project's own code.

| Component | License | Applies here | Role |
|---|---|---|---|
| `io.github.openhtmltopdf:openhtmltopdf-core`, `openhtmltopdf-pdfbox` | LGPL-2.1-or-later | LGPL-2.1 - a separate, replaceable library; source at https://github.com/openhtmltopdf/openhtmltopdf | Renders the PDF files the chat creates |
| `ch.qos.logback:logback-classic`, `logback-core` | EPL-2.0 **or** LGPL-2.1 | EPL-2.0 | Logging |
| `jakarta.annotation:jakarta.annotation-api`, `jakarta.transaction:jakarta.transaction-api` | EPL-2.0 **or** GPL-2.0 with Classpath exception | EPL-2.0 | Standard APIs |
| `jakarta.persistence:jakarta.persistence-api` | EPL-2.0 **or** EDL-1.0 | EDL-1.0 | Standard API |
| `org.eclipse.angus:angus-mail`, `jakarta.mail:jakarta.mail-api` | EPL-2.0 **or** GPL-2.0 with Classpath exception **or** EDL-1.0 | EDL-1.0 | Sends the daily report over SMTP |
| `org.codelibs:jhighlight` | CDDL-1.0 **or** LGPL-2.1-or-later | CDDL-1.0 - source at https://github.com/codelibs/jhighlight | Source code highlighting (Tika) |

### Left out on purpose

`com.github.junrar:junrar`, which Tika's archive parser brings, is excluded in `Backend/build.gradle`: its UnRAR
licence is not an open-source license (the code may not be used to re-create the RAR compression algorithm), and RAR
is not among the file types Zirmo reads.

## Frontend (Angular, shipped in the browser bundle)

| Component | License |
|---|---|
| `@angular/*` (core, common, compiler, forms, router, platform-browser, animations) | MIT |
| `@angular/cdk`, `@angular/material` | MIT |
| `@ngrx/store`, `@ngrx/effects`, `@ngrx/store-devtools` | MIT |
| `@jsverse/transloco`, `@jsverse/transloco-locale` (the frontend's languages, with `@jsverse/utils`) | MIT |
| `marked` | MIT; its license includes John Gruber's original Markdown notice (BSD-3-Clause style) |
| `highlight.js` (the chat's code blocks, only the languages of `code-highlight.util.ts`) | BSD-3-Clause |
| `@codemirror/*` (state, view, language, streamparser, commands, lang-yaml, autocomplete), `@lezer/*` (common, lr, highlight, yaml), `style-mod`, `w3c-keyname`, `crelt`, `@marijn/find-cluster-break` - the task editor (CodeMirror 6) | MIT |
| `@foblex/flow` with `@foblex/2d`, `utils`, `mediator`, `platform` - the task graph | MIT |
| `@dagrejs/dagre`, `@dagrejs/graphlib` - the task graph's layout | MIT |
| `rxjs` | Apache-2.0 |
| `@material/material-color-utilities` | Apache-2.0 |
| `tslib` | 0BSD |

### Fonts and icons

They end up in the bundle as files, not only as code:

| Component | License | Note |
|---|---|---|
| `@fontsource-variable/inter` (the Inter font) | SIL Open Font License 1.1 | The OFL allows redistribution and embedding; the font may not be sold on its own and keeps its name. |
| `material-icons` (Google's Material Icons font, filled and outlined) | Apache-2.0 | Icon font |

`ng build` writes the full license texts of everything in the bundle to `Frontend/dist/alpdesk-ai/3rdpartylicenses.txt`.

## Container image

The image of a release (`ghcr.io/xprojects-de/alpdesk-ai:<version>`) is based on `eclipse-temurin:25-jre-resolute`:
Ubuntu 26.04 with the Eclipse Temurin Java runtime (GPL-2.0 with Classpath exception), plus Ubuntu's **ffmpeg** package and
its libraries (GPL-2.0-or-later in Ubuntu's build). The application runs ffmpeg as a separate program to convert
uploaded audio and video; it is not linked into the jar, so its license does not extend to the project's code. The
sources of every Ubuntu package are available from Ubuntu (`apt-get source <package>`, https://launchpad.net/ubuntu),
those of Temurin from https://adoptium.net. The release's compose file also starts PostgreSQL with pgvector
(`pgvector/pgvector:pg18`, PostgreSQL License) and Caddy (Apache-2.0); their images are pulled from their publishers,
not published with the release.

## Sandbox image

The sandbox for the chat's Python and shell (`ghcr.io/xprojects-de/alpdesk-ai-sandbox:<version>`, built from
`Backend/podman/sandbox/Dockerfile`) is based on `ubuntu:26.04` and adds Ubuntu's packages `python3` (PSF-2.0), `python3-seccomp` and `libseccomp2`
(LGPL-2.1), `bash`, `findutils`, `diffutils`, `grep`, `gawk`, `sed`, `gzip` (GPL-3.0-or-later), `coreutils`, `jq`
(MIT), `sqlite3` (public domain), `file` (BSD-2-Clause), `bzip2` (bzip2 license), `xz-utils` (0BSD/public domain) and
`unzip` (Info-ZIP). They run as separate programs, unmodified, and do not extend to the project's code; their sources
are available from Ubuntu as above. The Python libraries in its venv, exactly as pinned in `Backend/podman/sandbox/requirements.txt`:

| Library | License |
|---|---|
| numpy (its wheel bundles OpenBLAS, BSD-3-Clause, and the GCC runtime, GPL-3.0 with the GCC Runtime Library Exception) | BSD-3-Clause |
| pandas, contourpy, cycler, kiwisolver, python-dateutil | BSD-3-Clause |
| matplotlib (bundles FreeType, FTL, and Qhull) | Matplotlib License (PSF-based) |
| openpyxl, et_xmlfile, fonttools, pyparsing, python-docx, python-pptx | MIT |
| lxml (its wheel bundles libxml2 and libxslt, MIT; parts from CPython, PSF-2.0) | BSD-3-Clause |
| XlsxWriter | BSD-2-Clause |
| typing_extensions | PSF-2.0 |
| tzdata | Apache-2.0 |
| pillow | MIT-CMU (HPND) |
| packaging | Apache-2.0 or BSD-2-Clause |

The sandbox's HTTP server runs from a venv of its own, exactly as pinned in `Backend/podman/sandbox/requirements-server.txt`:

| Library | License |
|---|---|
| starlette, uvicorn, click, idna | BSD-3-Clause |
| anyio, h11 | MIT |
| typing_extensions | PSF-2.0 |

The image carries `LICENSE`, `NOTICE` and this file under `/usr/share/doc/alpdesk-ai-sandbox/`.

**The video sandbox** (`ghcr.io/xprojects-de/alpdesk-ai-sandbox-video:<version>`, the same Dockerfile's target
`video`) is the sandbox above plus Ubuntu's packages **`ffmpeg`** with its libraries (GPL-2.0-or-later in Ubuntu's
build) and `fonts-dejavu-core` (Bitstream Vera license, public domain changes), run as separate programs or read as
data, unmodified, their sources available from Ubuntu as above; the Python libraries exactly as pinned in
`Backend/podman/sandbox/requirements-video.txt`:

| Library | License |
|---|---|
| rtmlib | Apache-2.0 |
| onnxruntime | MIT |
| opencv-python-headless (bundles FFmpeg's libraries, LGPL-2.1, the AV1 decoder dav1d, BSD-2-Clause, and Qt-free OpenCV) | Apache-2.0 |
| flatbuffers | Apache-2.0 |
| protobuf | BSD-3-Clause |
| tqdm | MPL-2.0 and MIT |

and the models rtmlib's RTMPose "balanced" runs on, fetched from OpenMMLab when the image is built and unmodified: the
person detector YOLOX-m trained on Human-Art (`yolox_m_8xb8-300e_humanart`) and RTMPose-m for 26 points of the body
with the feet (`rtmpose-m_simcc-body7_pt-body7-halpe26`), both from MMPose's model zoo under Apache-2.0
(https://github.com/open-mmlab/mmpose). They were trained on public datasets (Human-Art; Body7 - COCO, AI Challenger,
CrowdPose, MPII and others, Halpe), some of which allow research use only; OpenMMLab publishes the weights under
Apache-2.0 - whether that settles the datasets' terms for a use is for the operator to judge.

## Embeddings image

`ghcr.io/xprojects-de/alpdesk-ai-embeddings` (built from `Backend/podman/ollama/Dockerfile`, optional) is Ollama's
official image `ollama/ollama` (MIT; Ubuntu-based, with the GPU runtime libraries Ollama ships under their vendors'
terms) with the embedding model **bge-m3** of the Beijing Academy of Artificial Intelligence (MIT) pulled into it,
unmodified. The sources of Ollama are at https://github.com/ollama/ollama, the model's card and license at
https://huggingface.co/BAAI/bge-m3, those of the Ubuntu packages from Ubuntu as above.

## Reranker (not shipped)

`docker-compose.reranker.yml` and `docker-compose.reranker-gpu.yml` (optional) start Hugging Face's official image of
Text Embeddings Inference `ghcr.io/huggingface/text-embeddings-inference` (Apache-2.0,
https://github.com/huggingface/text-embeddings-inference), which downloads the reranker **bge-reranker-v2-m3** of the
Beijing Academy of Artificial Intelligence (Apache-2.0, https://huggingface.co/BAAI/bge-reranker-v2-m3) from Hugging
Face at its first start. Neither is part of the release; both come from Hugging Face directly.

## Tools (not shipped)

Only for development, build and tests, in no artifact that goes to users: Gradle, the Micronaut and Shadow Gradle
plugins, micronaut-openapi (Apache-2.0), Spock and Groovy (Apache-2.0), Testcontainers, docker-java, JNA, Byte Buddy,
Objenesis, JUnit, Hamcrest; Angular CLI, TypeScript (Apache-2.0), ESLint, Prettier, Vitest, jsdom, angular-eslint,
typescript-eslint (MIT).

## In the jar and the release

Every jar carries under `META-INF/third-party/` the project's `LICENSE`, `NOTICE` and this file, the backend's license
report with the license files of every library (`backend/`) and the frontend's licenses (`frontend-licenses.txt`,
written by `ng build`). The repository (https://github.com/xprojects-de/alpdesk-ai) carries `LICENSE`, `NOTICE` and
this file at its root.

## Updating this list

The build checks every library of the jar: `./gradlew checkLicense` (part of `check` and of every jar build) fails when
a library has none of the licenses in `Backend/config/allowed-licenses.json` - permissive licenses for every library,
weak copyleft only for the libraries named there. A dependency update that brings a new license therefore stops the
build until someone has looked at it: decide, then add it to that file and to this one.

This file is the readable overview and is not generated: after a dependency update, compare it with
`./gradlew generateLicenseReport` (`Backend/build/reports/dependency-license/dependency-licenses.txt`); the frontend's
part comes from the `license` field of `node_modules/<package>/package.json` (`npm ls --omit=dev --all`). The
sandbox's Python libraries: `Backend/podman/sandbox/requirements.txt` and `requirements-server.txt` hold every one; their licenses are in each package's metadata
(`pip show <package>` in the image's venv).
