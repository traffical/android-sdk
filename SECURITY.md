# Security policy

## Supported versions

The SDK is pre-1.0. Security fixes go into the latest `0.x` release.

## Report a vulnerability

Please do not open a public issue. Write to **security@traffical.io** and tell us the version, what
happens, and how to reproduce it. We answer within 3 business days. Please give us time to release a
fix before you publish anything.

## What to know when you use the SDK

- **API keys.** Use a publishable key (`traffical_pk_…`). Everyone who has your app can read the key,
  so never put a secret key into it.
- **Configs.** The config that the SDK downloads is on the device in clear text, with the conditions
  of your policies in it. Do not put anything into a condition that users must not see.
- **Data on the device.** The SDK stores the last config, waiting events, the anonymous ID, the user
  ID you pass to `identify`, and which exposures it has tracked. They are in the private storage of
  the app. Android can back up the anonymous ID, and none of the rest.
- **Data that leaves the device.** Events contain the unit key, the values you pass to `track`, the
  assignments, and those context fields that a policy is set up to log. Context is not sent
  otherwise. The requests use HTTPS and the certificates that the system trusts.
- **Permissions.** `INTERNET` and `ACCESS_NETWORK_STATE`. The SDK does not read the advertising ID or
  the Android ID.
