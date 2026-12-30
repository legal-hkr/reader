# <img src="metadata/en-US/icon.png" width="42"/> Reader

A private PDF and DjVu reader for Android with continuous and single-page views, dark pages, search, bookmarks and annotations saved in the PDF itself. It needs no permissions and has no Internet access.

**Current version**: v0.2.0

Source code and releases: [git.hnet.sh/hkr/reader](https://git.hnet.sh/hkr/reader)

Bug reports and feature requests: [github.com/legal-hkr/reader](https://github.com/legal-hkr/reader/issues)

## Overview

Reader opens only the PDF and DjVu files you choose. It asks for no permissions: it doesn’t scan your storage, has no Internet access and keeps no library, only a list of recent documents that you can turn off. PDF pages are drawn by Android’s own engine and DjVu pages by the app’s own decoder. Annotations are saved in the PDF itself, so other apps show them too, and the ones you delete are removed from the file, not just hidden.

## Screenshots

<img src="metadata/en-US/images/phoneScreenshots/1.png" width="200"/> <img src="metadata/en-US/images/phoneScreenshots/2.png" width="200"/> <img src="metadata/en-US/images/phoneScreenshots/3.png" width="200"/> <img src="metadata/en-US/images/phoneScreenshots/4.png" width="200"/> <img src="metadata/en-US/images/phoneScreenshots/5.png" width="200"/> <img src="metadata/en-US/images/phoneScreenshots/6.png" width="200"/>

## Features

### Reading

- **PDF and DjVu**: Both formats share the same views, search, bookmarks and settings
- **Views**: Continuous or single page, in portrait and landscape, set separately for each document if you like
- **Dark pages**: Light paper turns dark, colored print keeps its hues and photos keep their colors
- **Cropped margins**: The same crop for the whole document makes the text larger without cutting any of it off
- **Columns**: Double-tap a column of text to fit it to the screen
- **Comfort**: Full screen with a tap, a fast scroller, turning pages with the volume keys, and a screen that stays on for as long as you set

### Navigation and search

- **Contents, pages and bookmarks**: All in one panel; page previews can also stay beside the document
- **Links**: Links within the document, with a way back; web addresses are shown in full before they open in the browser
- **Search**: The whole document, with a list of results, ignoring case and accents; scans with a text layer can be searched too
- **Text**: Select and copy text, with lines joined back into paragraphs, or send it to another app, such as a translator

### Annotations in PDF files

- **Highlighter**: Four colors; highlighting the same place again doesn’t make it darker
- **Pen and eraser**: Three pen widths; the eraser removes every line, highlight and text it touches
- **Text**: Three sizes, in any script, with an optional background
- **Changes**: Recolor or delete annotations and move drawings and text, with Undo and Redo; unsaved annotations are kept if the app closes
- **In the file**: Annotations are saved in the PDF itself, or in a copy if the file is read-only or signed. Deleted annotations are removed from the file. Once you delete all of yours, the file is identical to the original, byte for byte, unless you changed annotations from other programs
- **Other programs**: Highlights, underlines and drawings made elsewhere are shown, and highlights and drawings can be changed

### Documents

- **History**: Recent documents open where you left off; swipe to remove one, clear them all or turn the history off
- **Protected files**: Opens password-protected PDF files; passwords are never stored
- **More**: Print, share, save a copy, open in another app and see the document’s details

### And also

- **Backup and restore**: Settings, in a file you choose
- **Language**: English, Polish, German, Spanish, French, Japanese or Simplified Chinese, independent of the system language

## Known limitations

- Forms in PDF files are shown but can’t be filled in
- Annotations can’t be added to DjVu files, and existing ones aren’t shown
- DjVu documents split into several files and encrypted DjVu files can’t be opened

## Permissions

None, not even Internet access. Files reach the app one at a time, through the system’s file picker or from other apps.

## Requirements

- Android 14 (API level 34) or higher
- For search, selecting text, fitting columns and passwords in PDF files: Android 15, or Android 14 with SDK extension 13
- For annotations: SDK extension 18, which comes with system updates

## Building

```bash
git clone https://git.hnet.sh/hkr/reader.git
cd reader
./gradlew :app:assembleDebug
```

Before building, set the Android SDK path in `local.properties` (`sdk.dir=…`). To run the unit tests, use `./gradlew test`.

## Contributing

Development happens on [git.hnet.sh](https://git.hnet.sh/hkr/reader), where releases are also published. The [GitHub repository](https://github.com/legal-hkr/reader) is a read-only mirror, updated on every push, and the place to report problems:

- **Issues**: Open them on [GitHub](https://github.com/legal-hkr/reader/issues) and include the app version and your Android version
- **Pull requests**: Welcome on GitHub as well, but they can’t be merged there. Accepted changes are applied on git.hnet.sh and reach the mirror from there, so the pull request itself is closed rather than merged

## Tech stack

- **Language**: Kotlin
- **Min SDK**: Android 14 (API 34), **target SDK**: API 37
- **UI**: Jetpack Compose with Material 3 Expressive
- **PDF**: Android’s own engine for drawing, text and search; the app’s own parser and writer for contents, links and annotations
- **DjVu**: The app’s own decoder in pure Kotlin
- **Data**: Room and DataStore

## License

[GPL-3.0](https://www.gnu.org/licenses/gpl-3.0.en.html)

## Acknowledgments

- The documents in the screenshots come from the [European Environment Agency](https://www.eea.europa.eu): [Europe’s state of water 2024](https://www.eea.europa.eu/en/analysis/publications/europes-state-of-water-2024), available under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), and, in the Polish screenshots, [Woda to życie (EEA Signals 2018)](https://www.eea.europa.eu/en/analysis/publications/eea-signals-2018-water-is-life). The highlights and drawings on their pages were added to show the app
- [Claude](https://claude.ai) by Anthropic – AI assistant that provided valuable support during the development process, helping with code implementation, architecture decisions and documentation
