# ⚡ FlashTransfer

**Fast, simple wireless file transfer from Android to Windows PC over local Wi-Fi.**

Currently focused on the **MVP (Phone → Windows PC)**:
- Automatic Windows PC discovery on local Wi-Fi (UDP port `5051`) + manual IP fallback
- Simple TCP file streaming (port `5050`) with 256 KB chunks
- Streaming SHA-256 integrity verification
- Modern PySide6 Windows Receiver UI with Accept/Decline prompt, auto-accept toggle, live speed (`MB/s`), and progress tracking
- Python test sender (`desktop/test_sender.py`) to test and benchmark transfers without needing an Android build first

---

## 📁 Project Structure

```text
FlashTransfer/
├── desktop/
│   ├── main.py                 # Launch the PySide6 Windows Receiver GUI
│   ├── test_sender.py          # CLI test sender to simulate phone transfers
│   ├── requirements.txt
│   ├── network/
│   │   ├── discovery.py        # UDP beacon broadcaster & probe responder
│   │   ├── framing.py          # Length-prefixed JSON control message helpers
│   │   └── server.py           # TCP receiver server & transfer session handler
│   ├── transfer/
│   │   ├── integrity.py        # Streaming SHA-256 & safe filename helpers
│   │   ├── receiver.py         # Chunked file writer & verification
│   │   └── sender.py           # Simple TCP sender (used by test_sender & tests)
│   └── ui/
│       └── main_window.py      # PySide6 desktop GUI
├── android/
│   ├── build.gradle.kts
│   ├── settings.gradle.kts
│   └── app/
│       ├── build.gradle.kts
│       └── src/main/
│           ├── AndroidManifest.xml
│           └── java/com/flashtransfer/app/
│               ├── MainActivity.kt
│               ├── model/TransferModels.kt
│               ├── network/DiscoveryClient.kt
│               ├── network/FileSender.kt
│               ├── network/ProtocolFraming.kt
│               ├── ui/MainScreen.kt
│               ├── ui/TransferViewModel.kt
│               └── util/UriFileHelper.kt
├── protocol/
│   └── PROTOCOL.md             # Simple Phone -> Windows wire protocol spec
├── tests/
│   └── test_transfer.py        # Unit & end-to-end loopback tests
└── README.md
```

---

## 💻 Desktop Setup (Windows)

```powershell
python -m venv .venv
.\.venv\Scripts\activate
pip install -r desktop/requirements.txt
python desktop/main.py
```

To test locally using the included CLI test sender (simulating a phone):

```powershell
python desktop/test_sender.py path\to\file1.mp4 path\to\file2.jpg
```

To run automated tests:

```powershell
pytest -v
```

---

## 📱 Android Setup (Kotlin + Jetpack Compose)

1. Open the `android/` folder in **Android Studio** (JDK 17, Android Gradle Plugin `8.5.2`, `minSdk 26` / Android 8.0+).
2. Let Gradle sync dependencies, then connect your Android phone via USB (with USB Debugging enabled) and click **Run** (or build an APK via **Build → Build Bundle(s) / APK(s) → Build APK(s)**).
3. Ensure both your phone and Windows PC are on the **same Wi-Fi network**, start the Windows Receiver (`python desktop/main.py`), and tap **Scan Wi-Fi** (or enter the PC's IP shown on screen).
   - *Tip:* On Windows, allow Python / port `5050` TCP and `5051` UDP through Windows Defender Firewall if prompted on Private networks.
