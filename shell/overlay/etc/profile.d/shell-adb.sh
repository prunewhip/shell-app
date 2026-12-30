# adb to this phone (adb-on, or Home > Settings > Phone control). Its server listens on a file only this app can open:
# on the usual port 5037 every app on the phone could use it.
export ADB_SERVER_SOCKET=localfilesystem:/data/data/home.shell/files/usr/var/run/shell-adb.sock
export ADB_MDNS_AUTO_CONNECT=0
