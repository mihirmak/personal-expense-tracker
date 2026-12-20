# ADR 4: The API is local-only; there is no login

**Status:** accepted for a single-machine tool; **must be revisited before any network exposure**

**Context.** The app holds a complete financial history and runs on the user's own computer. A login screen protects little there (anyone with the computer can open the database file), but a web page the user visits could otherwise send requests to `127.0.0.1:8080`.

**Decision.** The server binds to 127.0.0.1. `LocalOnlyFilter` rejects any request whose `Host` is not a loopback name and any cross-site `Origin`, which blocks other websites and DNS-rebinding. Every `/api` call must carry `X-User-Id`; an unknown user is a 400. The header selects *whose data*, it does not prove *who is asking*.

**Consequences.** Simple to run, safe against the browser-based attacks that matter locally. It is not authentication: anyone on the machine can pick any user. If the app is ever hosted or used from another device, this decision is void and real authentication (and encryption at rest) are required first. Encrypting the database file (SQLCipher) is likewise out of scope until then; the backups are plain copies.
