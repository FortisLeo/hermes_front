# Sourced by root scripts (T and U already set): run a command as the Termux user *with* the app's supplementary groups.
# A plain `su $U` drops them; without inet (3003) the process has no network, so a tmux server started that way gives a
# gateway that cannot resolve names or reach the model.
APPID=$((U - 10000))
as_termux() { su -g "$U" -G 3003 -G 9997 -G $((20000 + APPID)) -G $((50000 + APPID)) "$U" -c "$1"; }
