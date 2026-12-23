# Privacy and data protection

For whoever runs an installation of Zirmo. This is an overview of what the software stores and sends where - not
legal advice. Under the GDPR, the author of the software is neither controller nor processor of your data: the software
runs on your server, and the author never receives any of it.

## Who is responsible

- **The operator** (whoever installs and runs Zirmo, the admin) usually acts as a **processor** for the
  companies it serves (Art. 28 GDPR) - a data processing agreement with every tenant is needed.
- **Each tenant** (a company using the installation) is the **controller** for the data its people and its client
  software put in: its documents, its users' chats and files.
- **The AI providers** (Anthropic, OpenAI, Google, Amazon Bedrock, or the operator's or tenant's own model servers) receive data
  to answer and are **sub-processors** - see "What leaves the server". So is **Tavily**, where a tenant uses the
  chat's web search.

A company running Zirmo for itself only is operator and controller at once.

## What is stored where

| Data | Where | Personal data in it |
|------|-------|---------------------|
| Tenants, users (username, display name, password hash, the frontend's language, the last login, since when its sessions are valid, the count of wrong passwords in a row and until when they lock the account, which users the admin marked as one person's), admin flags, user groups and their members (each group's knowledge areas and levels for connected software), access requests (WAM user name, name and the browser's language) | management database | yes - the employees' accounts |
| With the WAM proxy's IDM groups checked (`APP_WAM_GROUPS_HEADER`): the IDM groups the proxy sent on each user's last request | management database, replaced on every change, deleted with the user - and all of them when the app starts without the check | yes - which groups of the company's directory a person is in. Since 2.0.0 they also decide the members of a group with a WAM group, and a person they list in such a group gets a user in that tenant at the sign-in (username and name as the proxy sends them, no password) - kept like any user until a tenant admin deletes it |
| API keys of the client software, MCP keys | management database | SHA-256 hash and a display prefix only |
| Provider keys, keys of own model servers, keys of connected software, the token of a tenant's sandbox, the passwords of file stores | management database | encrypted (`APP_SECRET_KEY`) |
| The OAuth sign-in of connected software: the authorization server's addresses, the client id (and a client secret the server gave or a tenant admin entered), the access and refresh token, their expiry and scopes; while a sign-in runs the tenant admin who started it, the PKCE verifier and the page to return to | management database, deleted with the connection, a key entered, a new address or "Remove sign-in"; the tokens alone go when the server refuses to renew them | secret, verifier and tokens encrypted (`APP_SECRET_KEY`); the tokens stand for the person who signed in at the software's server |
| File stores (name, server, user name, folder, the confirmed fingerprint, the last check's outcome; for S3 the endpoint, region, bucket and access key id; for SharePoint / OneDrive the directory and app id, site and library) - the password, S3's secret access key and SharePoint's client secret encrypted like the keys above | management database | the user name on the tenant's server |
| Knowledge sources (name, store, folder, area, file pattern, schedule, the last run's numbers and error code) | management database | none beyond the folder's name |
| What a knowledge source saw: each file's path, size and time, its document or the code why it was refused | the tenant's own database | the files' paths - deleted with the file's document when the file vanishes, and with the source |
| Scheduled tasks (their text, check points, recipients) | management database | the e-mail addresses of the recipients |
| A task's runs: what each step did, the lines read from the store's files (after the task's filter, with what it masks replaced by `***`), the findings with their evidence lines | the tenant's own database | whatever the files contain and the task does not mask (log files often hold names, user names, addresses) - 14 days after the run ended (`APP_TASK_RUN_RETENTION_DAYS`; set empty: until a tenant admin deletes the run, or its task). One run per task stays longer: its last run that ended successfully (also with unclear findings) is kept until a later one takes its place, a tenant admin deletes it or the task is deleted - the next run reads on from its start |
| A task's documents (`read_documents`, `extract`): each document's text - an image's or a scanned page's as the image model read it - and the row of fields taken out of it, with the document's path and checksum | the tenant's own database | whatever the documents contain (invoices: names, addresses, bank details, amounts) - with the run, 14 days after it ended like its lines - those of the task's last successful run as long as that run is kept |
| How far a task has read each file: its path, the position and when the file last changed | the tenant's own database | the files' paths - kept with the task until it is deleted, also for a store it no longer reads |
| Usage per call (tenant, user, provider, model, tokens, amount, time) | management database | yes - who used which model when |
| The company's documents: their text, chunks and embeddings | the tenant's own database (`tenant_...`) | whatever the documents contain |
| The original of an image or a scanned document, until it was read | file storage (`APP_STORAGE_PATH`) | whatever the image shows - deleted once its text was read; if reading fails, until the document is deleted or embedded again |
| Conversations and messages of the chat (with the connected software a conversation leaves out), pending tool calls | the tenant's own database | yes - questions and answers belong to a user |
| Files in the chat (uploaded, created, and returned by a tool of connected software - also one it returned as a link, fetched at once), converted copies of audio, page images of scans | file storage (`APP_STORAGE_PATH`, volume `files`) | whatever the files contain - until `APP_CHAT_FILE_RETENTION_DAYS` (14) after they were stored, an uploaded video `APP_CHAT_VIDEO_RETENTION_HOURS` (8) after its upload (set empty: until they or their conversation are deleted); then deleted with their text, their name, type and size stay listed in the conversation |
| The handbook's websites (static websites uploaded as a ZIP for everyone or a knowledge area) | file storage, their list in the tenant's own database | whatever the tenant puts on them - read by people only, never sent to an AI provider |
| The question's files while its code runs (sent files and conversation files, what the code writes) | the tenant's own sandbox, in memory (`/work`, `/tmp` and the other writable places) | whatever the files contain - deleted when the answer ends, after 5 minutes idle at the latest; never in another tenant's sandbox |
| Server log | container log | ids of tenants and users in errors and warnings, the path of a file store's file that could not be read; never a document's content, a prompt or a provider's answer |
| The last 1000 warnings and errors of the log, for the daily report and the admin's page "Application log" | the app's memory - a restart empties it | as the server log |
| Backups | wherever the operator puts them | everything above |

Besides the session's token, user name and roles (removed at logout), the browser keeps the colour scheme, the chat
model chosen last, the width of the chat's conversation list, the key of the tenant's own login page, if it was
used, and the tenant chosen last by a person with users in several tenants (`localStorage`) - these five stay after a
logout, so the next user of the same browser starts with them; the last two tell which company was used. With WAM a logout marks the browser tab (`sessionStorage`, gone
with the tab). The frontend's language before the login is the browser's own.

Not stored: the model's reasoning shown while it thinks, and - with an API key whose "Verlauf speichern" is off -
anything of the client software's questions but the usage. Questions through the MCP server (Claude Code, GitHub
Copilot) are not stored either, only their usage: the files their answer creates or a connected software returns are
written to the file storage for the moment of the answer, go to the MCP client with it and are deleted at once.

## What leaves the server

Every model call sends data to the provider of the model in use:

- **Embedding a document** sends its text in chunks to the tenant's embedding model; images and scanned pages go to
  the model the admin marked to read them.
- **A chat question** sends the tenant's instructions, the conversation's history, the excerpts the search found
  (and, when the model reads on, larger parts of those documents - at most 30,000 characters per answer),
  the files read in that conversation and the results of tools (including answers of connected software) to the chat
  model.
- **Prompt caching**: the rounds of one answer (and of a task's step) ask Anthropic (or Amazon Bedrock) to cache the
  prompt they share - Anthropic keeps it up to 5 minutes for the next round to read, isolated per organisation; OpenAI and Gemini cache
  repeated prompts on their own. Nothing else is sent for it.
- **Audio** is transcribed by the catalog's transcription model.
- **Code execution** (when the tenant has a sandbox of its own): the question's files go to that sandbox, a container
  of the installation itself - not to a provider, not to another tenant's -, and are deleted there when the answer
  ends; what the code prints goes
  to the chat model like any tool result, and so do the images the model asks to see of what the code wrote (e.g.
  frames cut out of a video) - only those, not the file they came from. A file of the session the model hands to the
  user (a marked still, a clip) is stored as a file of the conversation like one it created.
- **Checking a file store** (SFTP, FTPS) connects to the tenant's own server: the user name and - once the server's
  fingerprint is confirmed - the password go there, and the names of the folder's first entries come back; they are
  shown, not stored. An S3 store (Amazon S3 or a compatible one the tenant names) gets the access key's ID and
  requests signed with its secret - the secret itself is not sent; the same names come back. A SharePoint store
  sends the app's client secret to Microsoft's login and reads through Microsoft Graph with the token it gets; the
  files already lie with Microsoft 365, nothing of Zirmo goes there. So are the folder names listed when a knowledge source's folder is chosen.
- **A knowledge source** reads the files of a folder of the tenant's own store - subfolders included, only files of a
  type that is read - and stores them as documents of the company knowledge or an area: their text in the tenant's
  database, embedded with the tenant's embedding model (the text's chunks go to that model's provider, scans and
  images to the image model, as for an upload). A file that vanishes from the folder is deleted from the knowledge at
  the next complete listing; a document deleted by hand comes back when its file changes.
- **A scheduled task's run** reads the matching files of the tenant's own store; the lines its filter keeps go to the
  tenant's chat model (the provider of that model, with the tenant's or the admin's key) together with the task's
  check points - and the findings with their evidence lines to the verifying model. Without new lines nothing goes to
  a provider. Its mails (the findings with up to 20 evidence lines each, a failure, unclear findings) go to the task's
  recipients through the installation's mail server. **What a step masks** (`mask`: a password, a token, an e-mail
  address in the files) is replaced with `***` before a line is kept - it is neither stored with the run nor sent to a
  provider or in a mail; what a task does not mask goes as it is in the file. A `prompt` step sends its prompt and the answers, lines or
  findings of its inputs to the tenant's chat model; its answers are kept with the run like the findings, until the run
  or the task is deleted. A `read_documents` step reads whole documents of the store: an image or a scanned page goes
  to the tenant's image model (its provider) to be read; an `extract` step sends each document's whole text, one
  document per question, with the task's instructions and fields to the tenant's chat model - with `knowledge: true`
  the model may also search the company knowledge (not the areas). The rows are kept with the run; a `send_mail` step
  taking them mails the unclear rows with the documents' names and why. A `write_file` step writes the rows into a CSV
  of the tenant's own store - kept there as long as the tenant keeps the file; Zirmo never deletes it.
- **Mails filed as documents** (`.eml`, `.msg` - uploaded, pushed, imported or from a knowledge source; since
  21 December 2026): a mail holds names and e-mail addresses of third parties. Its sender, recipients (To, Cc), date,
  subject and text go into the knowledge - stored in the tenant's database and, embedded, to the embedding provider
  like any document's text; its attachments are not read, only their file names go in. Whoever fills a knowledge area
  decides whether a mail belongs there - there is no switch per tenant.
- **A mailbox as a file store** (IMAP): its messages' attachments and texts (`mail.txt`: sender, recipients, date,
  subject, the text - the same layout as a mail filed as a document) are read like files - by a task's `read_documents` step (to the models as above) or by a knowledge
  source, which embeds them into the company knowledge or an area. A message older than the store's days drops out of
  the listing, and a knowledge source then deletes its documents: the days are how long mails stay in the knowledge.
  The mailbox itself is never changed. Checking the store signs in and shows whoever checks the date and
  number of its newest messages (50 at most) - no sender, subject or text.
- **"Draft with AI"** sends the tenant admin's description, the names of the tenant's file stores (with their folders
  and the names of up to 20 of the newest files in each folder) and chat models, and - when a task is changed - its
  current text to the tenant's chat model; no file's content. The draft is not stored. The client software with a key
  the task is assigned to, and an MCP client with an MCP key the task is assigned to, get a run's findings with their
  evidence lines, the answers it hands on (the last answers of the prompt steps it mails) and the rows its extract
  steps took out of documents - not the other lines read, not the documents' text. Of a run that failed they get
  its error message too, which may name what could not be reached or read: a file store's file, a connected software.
- **An image asked for in the chat** sends the instruction the chat model wrote and the conversation's images it names
  to the tenant's image model (Google Gemini for now); the image it creates is stored as a file of the conversation.
- **A web search in the chat** (only where the admin assigned the web search to the tenant and a tenant admin turned
  it on for the asker's group, API key or the MCP server - or wrote `web: true` into a scheduled task's step) sends
  the search query the chat model wrote to Tavily, with
  the tenant's or the admin's Tavily key - never a document, a file or the conversation. The model is told to put only
  the public topic into a query, never names, numbers or details from the company's documents or files; that it never
  does cannot be guaranteed - a model may still carry a word of a document (a product name) into a query. The pages
  found go to the chat model like a document's excerpts, and their addresses are shown as the answer's sources; the
  usage records the number of searches.
- **A web search by an MCP client** (only with an MCP key whose web search a tenant admin turned on): the client's
  own model - Claude Code, Copilot - calls the MCP server's tool `web_search`, and the query it wrote goes to Tavily
  the same way. Zirmo sends nothing else along and does not see what the client's model has read before; how often
  it searches is the client's matter. The usage records every search; the queries are not stored.
- **A search with a reranker** (only where the admin assigned one to the tenant and the tenant chose it) sends the
  question and the passages the search found - up to 40, from the asker's documents only - to the reranker's server,
  an own server the operator runs (e.g. Text Embeddings Inference in the app's network); it keeps nothing and answers only
  scores. The usage records the call.
- **A prompt of connected software** sends the values a user typed into its form to that software (the tenant's
  own), which makes the text that lands in the user's input field.
- **An answer through the MCP server** goes to the MCP client that holds the tenant's MCP key (Claude Code, GitHub
  Copilot) - with the files the answer created and the files a connected software's tool returned in it.
- **An MCP key's description** - a text the tenant admin writes about what the key releases - is sent to every MCP
  client using that key, in the server's instructions and its tool descriptions.
- **A search through the MCP server** (`search_knowledge`, `read_document`) sends the passages found and the parts of
  documents read - with the documents' paths and ids - to that MCP client, from the company knowledge and the areas
  of the MCP key it was asked with. Its list (`list_documents`) sends the paths, titles (a document's first line),
  ids, lengths and dates of the last change of those documents, and the names of the key's areas. The client's own model reads them: with claude.ai, Claude Desktop or Cowork they reach
  Anthropic under the plan of whoever added the connector. Only the search query is embedded (by the tenant's
  embedding model); nothing of it is stored but the usage.
- **Connected software passed through to an MCP client** (a connection switched "Direkt an MCP-Clients", given to
  the MCP key): the client's arguments go to that software, and its results - text in full length, images, audio, the
  files it returns or links to a resource of its own (Zirmo reads them from the software and passes them on), structured
  content, `_meta`, every message of a prompt, and its tools' whole entries - go unchanged to the MCP client, whose own
  model reads them; with "Ressourcen an MCP-Clients" also the resources the client lists and reads. A link to a web
  address goes to the client as a link, which the client fetches itself - Zirmo fetches nothing for it. With claude.ai,
  Claude Desktop or Cowork all of it reaches Anthropic under the plan of whoever added the connector. Nothing of a call
  is stored; the tools' entries are kept as last read, until the tools are read again or the connection is deleted. The instructions the software gives about its
  tools are kept on the connection (at most 2,000 characters, until its address changes or it is deleted) and go to
  every MCP client of a key given it and into the assistant's prompt when the software's tools are offered.

Besides the model calls, **the daily report** (when the operator set a mail server and recipients) goes by e-mail to
the operator's addresses over the configured mail server, every morning: the active tenants' names with counts (users,
documents, questions, the users who asked), database sizes and usage amounts, and the warnings and errors of the log of
the last 24 hours - and what needs the operator: among it the name of a connected software whose sign-in has to be
repeated, with its tenant's name. No document names, no questions or answers, no names of people other than what a log line holds -
a file store's file that could not be read is named by its path.

Which providers a tenant's data may reach is decided by the admin (models assigned per tenant) - audio never goes to a
provider the tenant is not assigned. For data that must not leave the company, use models on your own servers
(`OLLAMA` or `OPENAI_COMPATIBLE`, see [architecture/ai-features.md](architecture/ai-features.md)).

For the big providers, check before use:

- **Where the data is processed** - a provider outside the EU/EEA is a transfer to a third country (Art. 44 ff. GDPR);
- **the data processing agreement** of the provider and whether its API terms exclude training on your data;
- **how long the provider keeps** requests (abuse monitoring, logs).

Claude and GPT can be reached in an EU region through a cloud account of the installation's own: Claude through
Amazon Bedrock (provider "Amazon Bedrock", e.g. Frankfurt with an `eu.` inference profile), GPT through Azure OpenAI
("OpenAI-compatible", a deployment of type "Data Zone EU") - see [architecture/ai-features.md](architecture/ai-features.md)
"Amazon Bedrock". The request then stays in the EU and goes to Amazon or Microsoft, not to Anthropic or OpenAI. As
the providers documented it in November 2026: Bedrock gives model providers no access to prompts and answers;
Azure may keep prompts for abuse monitoring and have them reviewed by its staff in the EEA, and only customers with a
Microsoft account team can have that switched off. For the newest Claude models (Fable, Mythos) both clouds keep
every request up to 30 days. The provider stays a US company, so the US CLOUD Act applies all the same.

### A2A

- **To an A2A agent a tenant connected** (the tool, or a tenant answering every question through its agent): the
  question, the files sent with it and those uploaded to the conversation since its last question (within 8 MB), the
  company's name, the asking user's username, its groups and the directory's groups, its language, the skills chosen - where a key
  asked instead of a user, the name of that API key or MCP key;
  a scheduled task's `call_agent` sends the extracted rows with their source, the task's name and the run's id, an
  assistant prompt step its question. The
  agent's answers and files are stored as the conversation's messages and files (a task's as its run), with the agent's
  context id and a waiting task's id.
- **To an A2A client asking the tenant's assistant at `/a2a`** with an MCP key: the answer, its sources and files - as
  for the MCP server. A streamed or `returnImmediately` question keeps its answer and files as a task of the key for
  24 hours (`APP_A2A_TASK_RETENTION_HOURS`), never the question (of a plain question only the id its answer names is
  kept that long, with the key) - except a further message a client sends to such a
  task while it runs: it is refused, ends the task and stays in it until the task is deleted; a webhook the client registered (stored encrypted)
  gets the task's events; both are deleted with the task, and with the tenant.

### Signing in to connected software (OAuth)

- **A sign-in a tenant admin starts** for a connected software that signs in with OAuth sends, to the authorization
  server the software's server names: the installation's client id - registered there dynamically with the
  installation's brand name as `client_name` and its callback address, or the address of the installation's client
  id metadata document, which that server fetches -, the PKCE challenge, the resource (the software's address) and the
  scopes offered; the tenant admin signs in at that server in the browser. The callback brings a code, exchanged with
  the verifier for the tokens; a renewal sends the refresh token. The server learns the installation's name and
  address and who signed in at it; the access token then goes with every call to the software, as a key does.

## Deleting

- **A tenant**: deleting it drops its database (`DROP DATABASE`) - documents, embeddings, conversations - and removes
  its users, keys and usage. A database that cannot be dropped stays behind unreachable; its name is logged, and the
  operator drops it by hand. Its files in the file storage are removed too; what cannot be removed stays behind
  unreachable and is logged. A file still being uploaded at that moment (a chat file, a document, a logo) may land
  after the removal and stays behind unreachable - the tenant's id is never given out again. Its sandbox's addresses
  and token go with the tenant row; the operator takes the sandbox container down (it holds nothing between answers).
- **A file store**: deleting it removes its server, user name and password at once; nothing of the server's files is
  kept by the app - except the lines a task's runs read, which stay with those runs, and how far a task read each of
  its files (path and position), which stays with the task. A store a task reads cannot be deleted before the task.
  They go with the tenant too.
- **A knowledge source**: removing it deletes its documents (text, chunks, a scan's original) and what it saw of each
  file - or, if the tenant admin chooses "Dokumente behalten", keeps its documents as ordinary uploaded ones, no longer
  kept up to date. A store a source reads cannot be deleted before the source. They go with the tenant too.
- **A scheduled task**: deleting it deletes its runs - with the lines read, the findings and the state kept between
  steps - and its read positions; a tenant admin deletes one run, or every ended run of a task, while the admin allows
  the tenant tasks (otherwise the admin does) - also the task's last successful run, which the 14 days leave. They go
  with the tenant too. A run an A2A client started through `/a2a` leaves a copy of its report and findings in that
  client's task, readable by the MCP key that started it until the task's retention (24 hours,
  `APP_A2A_TASK_RETENTION_HOURS`) has passed - also after the run or the task was deleted.
- **A user**: deleting it deletes its conversations with their files. Likewise **an API key**: revoking it deletes
  the client software's conversations it started. A conversation or file that cannot be removed (the database or the
  file storage briefly out of reach) stays behind unreachable, is logged and goes with the tenant. A question still
  being answered at that moment may store its conversation afterwards - reachable by no one, it goes with the tenant;
  so do the client software's conversations from before they belonged to a key. Its usage records stay for billing,
  with nothing of the user but its former id, which names no one any more.
- **A file of the chat** (uploaded, created, handed out or returned by a connected software) is deleted from the file
  storage `APP_CHAT_FILE_RETENTION_DAYS` (14) after it was stored, an uploaded video `APP_CHAT_VIDEO_RETENTION_HOURS`
  (8) after its upload - by an hourly job, together with its text in the tenant database (extracted on upload, a
  transcript). The conversation keeps its name, type and size, marked expired; its messages stay. A file that cannot be
  deleted at that moment is tried again at the next run. Set empty, a retention is off. A file an answer had created when the
  app was stopped before the answer was stored (a restart, an update) stays in the file storage unreachable - no
  conversation shows it, no retention finds it - and goes with the tenant.
- **A document or a conversation** is deleted with its chunks or messages and files. What of a document cannot be
  removed at that moment stays behind unreachable and is logged: its chunks go with the next change of the embedding
  model or with the tenant, its file with the tenant. Every document uploaded into the company knowledge or a
  knowledge area can be deleted at once (before its ZIP is imported anew).
- **A handbook's website** is deleted with its files when it is removed or replaced by a new ZIP; a knowledge area
  with a website cannot be deleted before it. What cannot be removed at that moment stays behind unreachable and is
  logged; it goes with the tenant.
- **Taking a knowledge area away** from a group or key (or a user out of the group): new questions no longer find its documents, but answers already
  given stay in the conversations as they are - with what they quoted. Delete those conversations where that matters.
- **Backups** keep everything until they are rotated - plan a retention period, and delete or let backups expire after
  a deletion request where needed.
- **The providers** keep their own copies according to their terms; the software cannot delete them.

There is no automatic retention period: conversations and documents stay until someone deletes them. Set one as an
organisational rule with your tenants if they need it.

## Information to give the users

Tell the tenants' employees, e.g. in your privacy notice:

- that their questions, files and the company's documents are sent to the AI providers named - and, with the web
  search on for them, the search queries the assistant writes to Tavily,
- that their usage (who, when, which model, how much) is recorded,
- that the tenant's admins and the operator can set their password and so see their chats,
- that answers of an AI can be wrong and are not checked by a person.

## Not in the repository

Real company documents, chat histories, names and keys never go into this repository - not in specs, issues,
screenshots or comments. What is committed once stays in the Git history.
