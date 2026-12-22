# Google sign-in

There are no Google Play services in apksim, so an app's native "Sign in with Google" button has nobody to ask. By
default it now fails at once, with the error the API gives on a phone without Play services or without an account, and
the app can show its other ways in. With `--google-sign-in FILE`, and an OAuth client **of your own**, the button signs
in for real: an account chooser that belongs to the instance, Google's page in the instance's browser, and an ID token
that Google signed.

It cannot sign you in to somebody else's app: "Whose token" says why. The option needs a source checkout and is
experimental.

| The app | Signs in? | Why |
|---|---|---|
| Yours; `FILE` names the Web client its server checks for | Yes | The token's audience is the one the server expects |
| Yours; `FILE` names a Desktop client of the same project, and your server (or Firebase) accepts that client too | Yes, with `"serves"` | You decide whom your server trusts |
| Asks for the email or profile only (`requestEmail`, `requestProfile`) and sends no token to a server | Yes | There is no audience to match. Google shows your client's name on its page, not the app's |
| Somebody else's, whose server checks an ID token | No: 10, or `NoCredentialException` | Only Google can make a token for their client, for a caller it recognises as their app |
| Asks for a server auth code, Drive, Calendar or other scopes | No: 10 | Only Play services hand those out (`AuthorizationClient`, `requestServerAuthCode`, `GoogleAuthUtil`) |
| Somebody else's with a web sign-in (a Custom Tab or a link) | By that route, without this option | It opens in [the instance's own browser](https://apksim.dev/latest/simulator-window/#links-and-sign-ins) and comes back by the app's own redirect |
| Requires Play Integrity, SafetyNet or a Play services version check at start | No | There is no attestation here, and apksim does not imitate one |

"Yes" was measured with a local OpenID provider and Google's unmodified client libraries, not with a Google account: see
"What was checked".

## Setting it up

You need a Google Cloud project you own, the one your app already uses.

1. In the [Google Cloud console](https://console.cloud.google.com/auth/clients), choose a client.
   - **The Web client your app names** as its server client ID (`requestIdToken`, `setServerClientId`,
     `default_web_client_id`). Add an authorized redirect URI such as `http://localhost:8737/`. Google allows plain
     http for localhost. This is the way that needs no change to your server. Use a development project where you can: whoever has
     this client's secret can act as your server towards Google.
   - Or a new **Desktop app** client in the same project. It needs no redirect address, but its tokens are made for
     *it*, so your server has to accept its ID as one more audience. For Firebase Authentication that is Authentication >
     Sign-in method > Google > "Safelist client IDs from external projects".
2. If the consent screen is in testing, add the Google account to its test users.
3. Write the file and close it to others:

```json
{
  "client_id": "123-abc.apps.googleusercontent.com",
  "client_secret": "...",
  "redirect_uris": ["http://localhost:8737/"]
}
```

```bash
chmod 600 my-client.json
apksim browser install                                  # once: the instance's own browser
./apksim --google-sign-in my-client.json app.apk
```

| Key | |
|---|---|
| `client_id` | Required |
| `client_secret` | A Web client always has one, a Desktop client usually does. The file must then be closed to others (`chmod 600`) |
| `redirect_uris` | A Web client's registered `http://localhost:PORT/...` addresses. The first whose port is free is used, so register one for each instance that signs in at the same moment. Leave it out for a Desktop client |
| `serves` | Server client IDs whose apps may get a token made for `client_id`. Only for servers you know accept it: any other refuses the token |
| `issuer` | Another OpenID provider, such as a local one for tests. Default `https://accounts.google.com` |

Never commit this file, and never put a client of somebody else's app in it.

## What happens

- The button opens a chooser with this instance's accounts and "Add an account". Adding one opens Google's page in the
  instance's browser; your password goes to Google there, never to apksim or the app. **Cancel**, Back, or closing the
  browser tells the app that the person cancelled.
- Accounts belong to the data slot, as the browser's cookies do: two instances can be two people. `silentSignIn` and
  auto-select use only the account of their own slot. Once the app signs out or clears the credential state, neither
  signs in by itself until somebody has chosen an account again. An app that names one of the slot's accounts
  (`setAccountName`) gets that one without the chooser, signed out or not.
- An app that asks only for accounts used before (`setFilterByAuthorizedAccounts(true)`) gets a chooser without "Add an
  account", and `NoCredentialException` (16 for One Tap) if somebody new comes back from Google's page. That person is
  not kept.
- When Play services would answer without a page, so does this: a new token comes from the refresh token. An app that
  sends a nonce gets a visit to the browser each time, since only that puts the nonce in the token.

| | GoogleSignInClient | One Tap / Identity | Credential Manager |
|---|---|---|---|
| Cancelled | 12501 | 16 | `GetCredentialCancellationException` |
| No account yet, and the app asked for known ones | 4 (`silentSignIn`) | 16 | `NoCredentialException` |
| Cannot be served (the table at the top) | 10 | 10 | `NoCredentialException` |
| Another sign-in is open | 12502 | 16 | `GetCredentialInterruptedException` |
| Google cannot be reached | 7 | 7 | `GetCredentialUnknownException` |
| Refused, or a token that fails its checks | 12500 | 8 | `GetCredentialUnknownException` |
| **Without the option** | 12500; 17 for `silentSignIn` | 17 | `NoCredentialException` |

When an app cannot be served the log says why, for example that its server checks for another client.

Every other Play services API keeps failing with its usual error. `isGooglePlayServicesAvailable` does say yes with the
option, because the sign-in libraries go no further otherwise, but any service that is not here refuses the connection,
so nothing waits: location, push, `AuthorizationClient`, `GoogleAuthUtil` and Play Integrity were tried. In an app with a
Google Maps key, Play services are reported as too old, because the Maps library would otherwise load code that does
not exist and crash. Maps then says "update Google Play services", and so does One Tap in that app; the other two ways in
still work.

The control command `google-account` answers the chooser from a script: `status`, `list`, `pick EMAIL`, `add`, `cancel`,
`remove EMAIL`, and `url`, the address for a browser of your choice. That address is for one sign-in; do not share it.

## Where the tokens are

- The refresh token and profile are in `apksim-google-accounts.json` in the slot's device folder, readable by you only (0600).
  It is left out of slot archives, flight recordings and `crawl.py --keep-data`'s copies. ID tokens stay in memory. A test run (`--instrument`) writes nothing.
- On macOS the sandbox closes that file to every launch without the option, and to one with it that uses a slot of
  another name: it cannot be read, written, deleted, renamed, linked or copied, and no slot's device folder, nor a
  folder above it, can be renamed or cloned. A launch with the option can read, change and delete the accounts of slots
  of the same name of your other apps (each app's first slot is `default`; with `--data-slot NAME` it is that name alone). `--no-sandbox` and Linux have
  none of these limits.
- `--fresh` with the option deletes the accounts. Without it, the launch may not touch the file, so it leaves a mark, and
  the accounts are deleted the next time a launch of that slot with the option looks for them. Until then the token stays
  on disk; `google-account remove EMAIL` first, or deleting the file yourself, removes it at once.
- No token, code, secret or sign-in address goes to the log.
- **The app shares a process with apksim.** An app you launch with this option could read the file you gave and its
  slot's accounts if it tried to. On a phone they are in another process. So use the option with apps you trust, which
  means your own.
- Google's library inside the app keeps the last account, with its ID token, in the app's own preferences, as on a
  phone.

`google-account remove EMAIL` forgets an account here. To take the permission back at Google, use the app's `revokeAccess` or
[your Google account's connections](https://myaccount.google.com/connections). When Google does not take it back (no
network, too many requests, a refusal), `revokeAccess` fails and the account stays here, so the app can try again.

## Whose token

An ID token names whom it is for (`aud`). A server must check that this is one of its own client IDs
([Google's guide](https://developers.google.com/identity/gsi/web/guides/verify-google-id-token)); Firebase does the same.
On a phone the app names its server's Web client, and Play services ask Google for a token with that audience. Google
gives it because Play services vouch for which app is asking: its package name and its signing certificate, both
registered with the project.

Outside Play services, a client gets tokens for itself. A Web client's sign-in ends at that client's registered
addresses only, and needs its secret. So a token for another developer's server would take one of these, and apksim does
none of them: claiming to be their app (package and signature), using their secret, or making up a token. Google's iOS library sends an
`audience` parameter for its server client; nothing documents it for Desktop clients, so apksim does not send it.

## The ways compared

Researched on 2026-12-22 from the libraries' code, Google's documentation and trials with the fixture.

| Way | Audience for a third party's app? | Decision |
|---|---|---|
| **microG GmsCore** (Apache-2.0, read at `998388eba3cc`) | Yes, by its design | **Not used.** It asks Google for tokens with the calling app's package and signature as its own statement (`AuthRequest`: `callerPkg`, `callerSig`), needs a system that lies about signatures, and signs in on Google's page for device setup in a WebView whose user agent is changed to look like Google's own. apksim will not do these. Its WebView loads no pages either |
| **Your own OAuth client, in the instance's browser** | No: your own apps | **Built.** The code flow for installed apps, with PKCE and a loopback redirect, as Google documents for desktop programs |
| **The app's Web client, registered redirect** | For the project's owner | **Built**, the same code with `redirect_uris` |
| **Send the app to its web sign-in** | Yes, the app's own flow | Up to the app: the libraries have no such switch. apksim's part is to fail at once with the right error, and to open the app's link in the instance's browser |
| **No provider at all** | None | **The default**, with the errors in the table above |

What the libraries do, read from their code and traced:

- `isGooglePlayServicesAvailable` runs inside the app: it looks for the packages `com.google.android.gms` and
  `com.android.vending` and for Google's certificate on them. Without them it answers 9 (`SERVICE_INVALID`).
- `GoogleSignInClient` opens an activity of the app's own, which starts `com.google.android.gms.auth.GOOGLE_SIGN_IN`;
  silent sign-in, sign-out and revoke bind a service. It asks for Play services 12.4.51.
- One Tap and `getSignInIntent` bind Identity's service (17.8.95 or later), which gives a `PendingIntent`.
- Credential Manager 1.6 goes to the framework's own `CredentialManager` on Android 14 and later, so in apksim, with a
  Google type of option (`googleid`). Before this, that call was never answered.
- Firebase Authentication has no part of its own: it sends the ID token from one of these to its server.

## What was checked

Measured here, on a Mac:

- `scripts/google-sign-in-check.py`: Google's unmodified libraries in `testapks/google-signin-fixture`, against a local provider
  with made-up people. Two instances with an account each, cancel, denial, another audience, wrong signatures, a forged
  answer, refresh, restart, sign-out and revoke, `--fresh`, a Maps build, and a launch without the option.
- Omnivore 0.230.0 (AGPL-3.0, its published release, whose button uses Credential Manager), with and without the option:
  "Continue with Google" gives the app's own message, "Failed to authenticate with Google.", and its other ways in keep
  working.
- Google's published configuration has the endpoints, PKCE method and signature algorithm the code uses.

Not checked, because it takes a Google account and client: whether Google accepts an account in the instance's browser,
and the whole way through a real backend or Firebase. To check it, do "Setting it up" with your own project, press the
button, and see the app signed in. If Google's page refuses the browser, that is its decision: apksim does not disguise it.

Known limits: a rotation while the sign-in is open ends it. Play services libraries of the 8.x versions speak an older protocol
and get an error. The option starts a full launch (no warm standby) and is not for `apksim serve`, `beam` or `mcp`.
`apksim instance start` has no way to pass it: `apksim --data-slot ID --google-sign-in FILE app.apk` signs in with a
[saved instance](instances.md)'s data, but without its device and identity unless you give those options too. `apksim
instance delete` deletes the accounts with the data.
