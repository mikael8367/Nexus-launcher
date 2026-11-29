# Microsoft Minecraft Java authentication backend

`MicrosoftMinecraftAuthenticator` is the synchronous backend for Microsoft device-code authentication. The Accounts page integrates it through `accounts/ui/AccountSignInUi`: the UI asks for the public client ID, displays the user code, opens the verification URL, and runs network work off the main thread. Microsoft refresh credentials are persisted encrypted with Android Keystore; short-lived access tokens remain in memory. Device code avoids redirect-based browser OAuth/PKCE, and the existing manifest already declares `INTERNET`.

## Before a real login can work

1. Register Nexus Launcher as a **public/native client** in Microsoft Entra, with personal Microsoft accounts supported. Configure the app's own public **Application (client) ID** and device-code/public-client support.
2. Request `XboxLive.signin` and `offline_access`; do not create, embed, or request a client secret. A client ID is public configuration, not a secret.
3. Microsoft/Xbox/Minecraft service access may require the app registration to be authorized for Minecraft Java authentication. An unapproved registration can fail even when OAuth itself succeeds. This code cannot grant that authorization or bypass a service-side 403.
4. Enter the registered public client ID in the Accounts page when prompted. It is saved as public configuration; there is intentionally no fake/default ID in the source.

## Integration API

```java
MicrosoftMinecraftAuthenticator auth =
        new MicrosoftMinecraftAuthenticator(registeredPublicClientId);
MicrosoftMinecraftAuthenticator.DeviceCode code = auth.beginDeviceAuthorization();
// UI displays code.getUserCode() and opens code.getVerificationUri().
// Tell the user to finish sign-in in Microsoft's browser page.
// Run this blocking call on a worker thread, never on Android's UI thread.
MicrosoftMinecraftAuthenticator.MinecraftAccount account = auth.authenticate(code);
```

`authenticate` polls Microsoft device authorization and then exchanges the Microsoft OAuth access token through Xbox Live, XSTS, and Minecraft Services. It fetches the Java entitlements and profile. `hasJavaEntitlement()` is informational: Game Pass can provide a Java profile without the `game_minecraft`/`product_minecraft` ownership entries. The launcher still needs to decide whether a playable profile is sufficient for its product policy.

For later sign-ins, `auth.refresh(account.getMicrosoftRefreshToken())` refreshes the Microsoft grant and repeats Xbox/Minecraft authentication. The returned Minecraft token expires according to `getMinecraftTokenExpiresInSeconds()`; schedule renewal before expiry. The backend returns tokens in memory; the UI currently persists only the refresh credential and profile summary encrypted with Android Keystore, leaving short-lived access tokens in memory. The project still does not integrate these sessions with the game's authlib/session-launch pipeline or revoke tokens remotely.

## Sources

- Microsoft device-code protocol: https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-device-code
- Microsoft supported auth flows (native apps/device code; no confidential client secret in a mobile app): https://learn.microsoft.com/en-us/entra/identity-platform/msal-authentication-flows
- Xbox Live → XSTS → Minecraft Services request sequence, profile and entitlement notes: https://wiki.vg/Microsoft_Authentication_Scheme
