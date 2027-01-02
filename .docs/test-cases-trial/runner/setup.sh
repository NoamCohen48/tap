# setup.sh SERIAL : one clean phone, as the trial uses it
X="adb -s $1"
$X shell 'pm grant org.tasks android.permission.POST_NOTIFICATIONS; for p in READ WRITE; do pm grant org.tasks android.permission.${p}_CALENDAR; done; appops set org.tasks SCHEDULE_EXACT_ALARM allow; settings put global window_animation_scale 0; settings put global transition_animation_scale 0; settings put global animator_duration_scale 0; wm size 1080x4800; cmd alarm set-timezone America/New_York
content insert --uri "content://com.android.calendar/calendars?caller_is_syncadapter=true&account_name=loc&account_type=LOCAL" --bind account_name:s:loc --bind account_type:s:LOCAL --bind name:s:Cal --bind calendar_displayName:s:Cal --bind calendar_color:i:255 --bind calendar_access_level:i:700 --bind ownerAccount:s:loc --bind visible:i:1 --bind sync_events:i:1'
adb -s $1 shell settings put global heads_up_notifications_enabled 0
