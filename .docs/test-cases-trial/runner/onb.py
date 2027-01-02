import sys; from app import *
a=App(sys.argv[1])
try:
    a.sh(f"am start -W -n {PK}/com.todoroo.astrid.activity.TaskListActivity"); print(a.tap(has="without sync",w=3,wait=15)); print(a.texts()); a.save_base(); print(a.sh("ls /data/local/tmp/base"))
finally: a.close()
