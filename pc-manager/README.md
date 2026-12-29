# Zapret TV — PC Manager

Windows companion utility for discovering Android TV devices with ADB over TCP/IP and downloading the app's diagnostic ZIP to the PC.

## Build

The GitHub Actions workflow `.github/workflows/pc-manager.yml` builds a portable Windows folder and ZIP containing the manager and Android Platform Tools.

For a local build on Windows:

1. Install Python 3.11.
2. Download Google's Android SDK Platform Tools and put them in `pc-manager/platform-tools/`.
3. Run `pip install -r pc-manager/requirements.txt`.
4. Run `pyinstaller --noconfirm --clean --onedir --windowed --name ZapretTV-PC-Manager --add-binary "pc-manager/platform-tools/adb.exe;platform-tools" --add-binary "pc-manager/platform-tools/AdbWinApi.dll;platform-tools" --add-binary "pc-manager/platform-tools/AdbWinUsbApi.dll;platform-tools" pc-manager/manager.py`.

## TV setup

- The PC and TV must be reachable on the same LAN.
- Enable Android Developer Options and ADB/network debugging on the TV. Android TV versions differ in where this toggle is located.
- The first connection requires accepting the computer's RSA authorization prompt on the TV.
- If wireless ADB is unavailable, a USB-connected ADB device can also be selected.
- VPN software can isolate local networks. The manager scans active private IPv4 interfaces and ignores common VPN/virtual adapters; if discovery fails, allow local-network access in the VPN settings or use the TV's LAN IP with ADB enabled.

The manager does not disable or reconfigure the VPN. It only scans private local subnets for TCP port 5555 and then uses ADB to retrieve `cache/diagnostic-share/*.zip` via Android's `run-as` for the installed Zapret TV package.

Downloaded archives are saved under `%USERPROFILE%\Downloads\Zapret-TV-Logs`.
