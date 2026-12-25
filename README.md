# Ledge for Android

A lightweight, modern file manager for Android 9 and newer. The file work is
written in Rust, the screens in Kotlin. The Windows version is
[here](https://github.com/kgp-wtf/ledge).

<p>
  <img src="docs/home.png" width="30%" alt="The start page with storage, folders and a gear for settings">
  <img src="docs/selection.png" width="30%" alt="Two selected files in the dark theme">
  <img src="docs/grid.png" width="30%" alt="A folder shown as a grid">
</p>

## Download

Get **Ledge-Android-….apk** from the [latest release](https://github.com/kgp-wtf/ledge-android/releases/latest)
and open it on your phone. It isn't from the Play Store, so Android asks whether
your browser may install apps, and Play Protect may warn that it doesn't know Ledge.

## What it does

- Copy, move, rename, delete, share, search, sort and group files.
- **ZIP files** open like folders. Look at single files, or extract some or all.
  You can also make ZIP files.
- **Trash:** deleted files can be restored until you empty it. You can turn it off.
- **Favorites** on the start page, and a grid view that is remembered per folder.
- Light and dark, following the phone or as you choose.
- File name extensions are hidden by default. Settings shows them.

## Privacy

Ledge needs access to all files, because managing them is its job. They stay on
your phone. It goes online only to look for its own updates: about once a day it
asks GitHub for the newest release. You can turn that off in Settings. It downloads
an update only when you tap Update, checks it, and Android asks you before installing.
There are no ads, accounts or tracking.

## Build it yourself

On Windows, you need Rust with the targets `aarch64-linux-android`,
`armv7-linux-androideabi` and `x86_64-linux-android`, JDK 21, and the Android SDK
(platform 37.2, build tools 37.0.0, NDK 30.0.16248370). Set `JAVA_HOME` and
`ANDROID_HOME`, then:

```powershell
.\build.ps1
```

The APK ends up in `dist`. Your own build has a different signature, so it can't
be installed over a released one.

## License

MIT, see [LICENSE](LICENSE). The glass effect is based on
[rust-glass](https://github.com/MasterKPG/rust-glass) by Mohammad Amara, also MIT.
