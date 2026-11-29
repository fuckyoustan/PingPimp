if [ -e /proc/sys/net/core/default_qdisc ]; then
    set_q=""
    for q in fq fq_codel cake htb sfq pfifo_fast; do
        if echo "$q" > /proc/sys/net/core/default_qdisc 2>/dev/null; then
            set_q="$q"
            break
        fi
    done
    echo "QDISC ${set_q:-locked}"
else
    echo "QDISC none"
fi
