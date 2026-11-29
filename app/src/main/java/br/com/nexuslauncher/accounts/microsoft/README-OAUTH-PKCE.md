# Microsoft browser sign-in (authorization code + PKCE)

`MicrosoftAuthorizationCodePkce` is integrated into the Accounts UI. When the player taps **Entrar com Microsoft**, the launcher immediately opens the authorization URL in the system browser (no embedded WebView and no password entry in the launcher), then handles the `msauth` callback and completes the existing Xbox/XSTS/Minecraft profile/entitlement flow. PKCE verifier and state remain in memory; the launcher stores account credentials through its existing encrypted account store. No client secret is used.

## Developer setup (required before sign-in works)

The public settings live centrally in `app/src/main/res/values/microsoft_oauth.xml`:

```xml
<string name="microsoft_public_client_id" translatable="false">YOUR-APP-CLIENT-ID</string>
<string name="microsoft_redirect_uri" translatable="false">msauth://br.com.nexuslauncher/YOUR-URL-ENCODED-SIGNATURE-HASH</string>
```

Values in the repository are intentionally empty safe placeholders. The app does not ask players to provide either value. With empty settings it displays that the launcher developer has not configured Microsoft sign-in and does not open an invalid URL. Replace them only with actual values from a Microsoft Entra app registration; never put a client secret in Android resources or the APK.

Register a public/native app for **personal Microsoft accounts** (or both organizational and personal accounts), enable public-client flow if required, and configure the Android platform using application ID `br.com.nexuslauncher` and the signing-certificate hash for the build. Use the exact redirect Entra generates, in the form `msauth://<package-name>/<URL-encoded-signature-hash>`. Preserve URL encoding exactly (for example `+` as `%2B` and `=` as `%3D`); debug and release signing hashes differ. This implementation targets Microsoft's `/consumers` endpoint, so organizational-only accounts are not supported. Any Xbox/Minecraft API access or approval needed for the real account flow remains separate from OAuth registration.

The manifest routes `msauth://br.com.nexuslauncher/` callbacks to the exported, `singleTop` `LauncherActivity`. Its `onCreate` handles the initial intent after the UI is created; `onNewIntent` updates the activity intent and forwards later callbacks. The intent filter uses a path prefix rather than embedding a signing hash; the PKCE backend then validates the full callback URI against the exact configured redirect, checks state, and consumes the callback once. Keep the Entra redirect, resource value, app package, and signing certificate aligned.

## Flow and lifecycle

The Accounts UI reads the build-time Android resources on tap, validates the client ID and Android redirect, creates a fresh PKCE request, and opens its authorization URL using `ACTION_VIEW` (Custom Tabs when available, system browser fallback). Browser return is processed on a worker thread. Returning from the browser without a callback cancels the pending request and lets the player retry. `LauncherActivity.onCreate` dispatches an initial callback after `showPage`; `onNewIntent` dispatches callbacks delivered to the existing `singleTop` activity. In both cases `handleMicrosoftCallback` clears the browser-open flag before the subsequent `onResume`, so resume does not mistakenly cancel an active callback.

Requests expire after 10 minutes, use `state` and PKCE S256, and callbacks are single-use. Network methods must stay off the main thread. The authorization code is consumed before the existing Xbox/Minecraft conversion completes; on network failure, start a fresh browser login. Never log callback URIs, authorization URLs, codes, or tokens.

## Scope and limitations

- Values are deliberately unconfigured in this checkout; no real Microsoft sign-in can succeed until the launcher developer adds valid Entra client ID and exact redirect values and registers the matching signing certificate.
- Login and account persistence are not yet connected to Minecraft execution; the launcher has no operational game runtime. Authentication success does not prove game launch or server access.
- This is a raw OAuth/PKCE implementation, not MSAL. Validate the actual Android browser/redirect setup and review Microsoft's current production guidance before release; real-device authentication has not been verified.
- Redirect callback routing is implemented by the existing activity/manifest; the callback itself is validated against the exact configured URI by PKCE code.

References: [MSAL Android browser-delegated setup](https://learn.microsoft.com/en-us/entra/msal/android/) · [Authorization code flow and PKCE](https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-auth-code-flow) · [Add an Android redirect URI](https://learn.microsoft.com/en-us/entra/identity-platform/how-to-add-redirect-uri).
