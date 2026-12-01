<h1 align="center">
  <img src="store-listing/en-US/readme/hero.jpg" width="100%" alt="Keepout: the network log, Home with protection on, and the app list with Wi-Fi and mobile data switches">
</h1>

<p align="center"><strong>See every connection. Stop the ones you didn't ask for.</strong></p>

<p align="center">A no-root firewall, encrypted DNS and VPN for Android. Block any app on Wi-Fi or mobile data, stop trackers before they connect, and read where each app went.</p>

<p align="center">
  <a href="https://play.google.com/store/apps/details?id=com.bernaferrari.keepout"><img src="https://play.google.com/intl/en_us/badges/static/images/badges/en_badge_web_generic.png" height="80" alt="Get it on Google Play"></a>
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22com.bernaferrari.keepout%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fbernaferrari%2Frethink-app%22%2C%22author%22%3A%22bernaferrari%22%2C%22name%22%3A%22Keepout%22%7D"><img src="assets/obtainium-badge.png" height="80" alt="Get it on Obtainium"></a>
</p>

## Your network, app by app

<p align="center">
  <img src="store-listing/en-US/readme/tools.jpg" width="100%" alt="Clock cut off on Wi-Fi and mobile data, Rethink DNS in use with its live lookup time, and the apps with the most blocked connections">
</p>

- **A firewall for every app.** Block Wi-Fi, mobile data or both with one tap, isolate an app, or add IP and domain rules. Universal rules cover apps in the background, with the screen off, or freshly installed.
- **Encrypted DNS that blocks trackers.** Use Rethink DNS with on-device blocklists, or your own resolver over DNS-over-HTTPS, DNS-over-TLS, DNSCrypt or ODoH.
- **Logs you can read.** Every connection and DNS query shows the app, the server, the country and whether it got through, with statistics for the hour, day or week.

## From Rethink to Keepout

Home trades four mode cards for one clear state, one action and what the firewall did today. The app list trades its icon strip and filter chips for search, sections and a Wi-Fi and mobile data switch pair on every app.

<p align="center">
  <img src="store-listing/en-US/readme/before-after.jpg" width="100%" alt="Rethink's home with mode cards and its app list beside Keepout's Home and app list">
</p>

Keepout is a fork of [Rethink DNS + Firewall + VPN](https://github.com/celzero/rethink-app) by Celzero, redesigned with Jetpack Compose and Material 3 Expressive, and stays under the [Apache License 2.0](LICENSE). The tunnel runs on Celzero's [firestack](https://github.com/celzero/firestack).

## On a bigger screen

<p align="center">
  <img src="store-listing/en-US/readme/big-screen.jpg" width="100%" alt="The network log on a landscape tablet beside the details of the selected connection">
</p>

## Private by design

- **It all happens on your phone.** Keepout filters through Android's `VpnService`; connections go straight to where they were headed, unless you route them through a WireGuard peer or proxy of your own.
- **DNS goes where you choose.** Rethink DNS by default, or any resolver you pick.
- **Your logs stay yours.** Traffic logs are stored on your device. You can turn logging off or export your own copy. Optional website icons are off by default. There are no ads.

Android allows one VPN at a time, so Keepout takes the place of any other VPN app.

<sub>Building from source or contributing? See [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md).</sub>
