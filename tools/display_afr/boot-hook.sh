# BEGIN DISPLAY_AFR_V1
# User-editable: enable/disable via /data/local/adbroot/display_afr/afr.sh.
if [ -f /data/local/adbroot/display_afr/state/enabled ]; then
    /system/bin/sh /data/local/adbroot/display_afr/afr.sh boot || echo '[display_afr] apply failed; inspect status'
fi
# END DISPLAY_AFR_V1
