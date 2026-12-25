#!/system/bin/sh
if ! am start -n org.pingpimp/.MainActivity; then
    echo 'Extract PingPimp.apk from the installed module ZIP and install it to use the remote.'
    exit 1
fi
