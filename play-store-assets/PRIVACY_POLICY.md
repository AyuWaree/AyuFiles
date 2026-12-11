# Privacy Policy — AyuFiles

**Effective date:** December 11, 2026  
**Developer:** AyuWare  
**Application:** AyuFiles (`com.ayuware.filemanager`)

## 1. Overview
AyuFiles is an offline-first local, root, and remote (FTP/FTPS/SFTP/SSH) file manager. Your privacy is fundamental: AyuFiles **does not collect, sell, transmit, or share personal data** with the developer or any third parties, and contains **no analytics SDKs or advertisements**.

## 2. Data Stored Locally on Your Device
All configuration and connection data remain strictly on your device in private application storage:
- **Bookmarks, appearance preferences, and sort settings.**
- **Remote server profiles (FTP, FTPS, SFTP, SSH):** hostnames, ports, usernames, passwords, and SSH private keys/passphrases entered by you. Sensitive fields (passwords, private keys, passphrases) are encrypted at rest using **AES-256-GCM** with keys managed by the Android Keystore (`AndroidKeyStore`).

## 3. Permissions Used
- **All Files Access (`MANAGE_EXTERNAL_STORAGE`):** Required for core file management (browsing, copying, moving, renaming, deleting, compressing, and sharing files across internal storage).
- **Network / Wi-Fi Access (`INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`):** Used solely to connect to FTP/FTPS/SFTP/SSH servers configured by you and to run the local Wi-Fi FTP server when explicitly started by you.
- **Foreground Service & Notifications (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`, `WAKE_LOCK`):** Used only while the built-in Wi-Fi FTP server is active so you can see its status and stop it at any time.

## 4. Network Connections
AyuFiles initiates network connections **only** to servers explicitly configured by you (FTP/FTPS/SFTP/SSH) or listens on your local Wi-Fi network when you start the built-in FTP server. No telemetry, crash reports, or background tracking requests are sent to AyuWare or third-party servers.

## 5. Root Access (Optional)
If your device has root access (`su`) and you explicitly grant root permission to AyuFiles via your root manager (such as KernelSU or Magisk), AyuFiles uses it only to perform file operations requested by you in system directories.

## 6. Data Deletion
You can delete any saved server profile, bookmark, or password at any time inside the app, or remove all locally stored data by clearing app data or uninstalling AyuFiles.

## 7. Contact
If you have any questions about this Privacy Policy, contact the developer at:  
**Email:** `ayuware@example.com` *(замените на ваш актуальный e-mail перед публикацией)*
