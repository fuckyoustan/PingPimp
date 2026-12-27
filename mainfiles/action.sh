#!/system/bin/sh
if [ "$(cat /data/adb/pingpimp/ui 2>/dev/null)" = webui ]; then
    if pm path io.github.a13e300.ksuwebui >/dev/null 2>&1; then
        am start -n io.github.a13e300.ksuwebui/.WebUIActivity -e id PingPimp
    elif pm path com.dergoogler.mmrl.wx >/dev/null 2>&1; then
        am start -n com.dergoogler.mmrl.wx/.ui.activity.webui.WebUIActivity -e MOD_ID PingPimp
    else
        echo "Open the WebUI from your root manager, or install KsuWebUI."
    fi
elif pm path org.pingpimp >/dev/null 2>&1; then
    am start -n org.pingpimp/.MainActivity
else
    echo "PingPimp app is not installed. Extract PingPimp.apk from the module ZIP."
fi
/data/adb/modules/PingPimp/system/bin/PingPimp status
sleep 3
