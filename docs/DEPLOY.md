# Deploying the server

One container, one data folder. CI publishes the image to
`ghcr.io/r0adkll/printdesk` on every push to `main` (tag `main`) and on
version tags (`v0.1.0` gives `0.1.0` and `0.1`).

## What it needs

| | |
|---|---|
| Port | 8080 inside the container (`PRINTDESK_PORT`) |
| State | `/data` (`PRINTDESK_DATA_DIR`): `db/printdesk.db`, `files/`, `session.key`. Back up all of it. |
| Health | `GET /healthz` answers `ok` |
| User | Runs as uid 1001 by default; any uid works if it can write `/data` |

Losing `session.key` only signs everyone out. Losing `db` or `files` loses
the library.

## Environment

| Variable | Needed | Meaning |
|---|---|---|
| `PRINTDESK_PUBLIC_URL` | for browser sign-in | The address people reach the server at, such as `https://printdesk.example.com`. Sign-in redirects return to `<this>/auth/callback`, and cookies are marked secure when it is `https`. |
| `PRINTDESK_OIDC_ISSUER` | for browser sign-in | The OpenID Connect provider's address. Leaving it unset turns browser sign-in off; API tokens still work. |
| `PRINTDESK_OIDC_CLIENT_ID` | with the issuer | |
| `PRINTDESK_OIDC_CLIENT_SECRET` | with the issuer | Keep it in a secret store, not in the unit file. |
| `PRINTDESK_OIDC_ALLOWED` | with the issuer | Comma-separated emails, usernames or subject ids allowed to sign in. The server refuses to start without it when an issuer is set. |

At the provider, register a client with the redirect address
`<PRINTDESK_PUBLIC_URL>/auth/callback` and the scopes `openid profile email`.

## First token

Nothing can call the API without a session or a token (D47). Make the first
token inside the container:

```
podman exec printdesk printdesk create-token desktop
```

The secret is printed once.

## A quadlet-style service, as a starting point

This follows the shape of the owner's other services. **It has not been
deployed**; treat it as a draft.

```nix
printdesk = {
  image = "ghcr.io/r0adkll/printdesk:main";
  identity = "user";
  uid = 1001;
  port = 8080;
  access = "private";
  subdomain = "printdesk";
  state."" = "/data";
  environment = {
    HOME = "/data";
    PRINTDESK_PUBLIC_URL = "https://printdesk.example.com";
    PRINTDESK_OIDC_ISSUER = "https://id.example.com";
    PRINTDESK_OIDC_CLIENT_ID = "printdesk";
    PRINTDESK_OIDC_ALLOWED = "you@example.com";
  };
  secrets.env.PRINTDESK_OIDC_CLIENT_SECRET = "printdesk/oidc-client-secret";
};
```

## Not there yet

- The nightly database snapshot (D17). Until it exists, a file-level backup
  can catch the database mid-write; SQLite usually survives that, but it is
  not guaranteed.
- A web page. After signing in, `/` answers 404; the API is all there is.
