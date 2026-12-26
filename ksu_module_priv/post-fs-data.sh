#!/system/bin/sh
MODDIR=${0%/*}
LOG="$MODDIR/post-fs-data.log"
exec >>"$LOG" 2>&1
echo "=== $(date) pulse_priv post-fs-data ==="

APK="$MODDIR/PulseDialer.apk"
PERM="$MODDIR/privapp-permissions-pulse.xml"
HELPER="$MODDIR/bindrec"
if [ ! -f "$APK" ] || [ ! -f "$PERM" ] || [ ! -x "$HELPER" ]; then
    echo "missing module files"
    exit 0
fi
chown root:root "$APK" "$PERM" "$HELPER" 2>/dev/null
chmod 644 "$APK" "$PERM"
chmod 755 "$HELPER"
chcon u:object_r:system_file:s0 "$APK" "$PERM" "$HELPER" 2>/dev/null

# KernelSU/Zygisk unmounts bind mounts whose source lives under /data/adb/modules
# in app processes. Keep plain copies on /data and bind from there instead.
ASSETS=/data/pulse_priv_assets
mkdir -p "$ASSETS"
cp -f "$APK" "$ASSETS/PulseDialer.apk"
cp -f "$PERM" "$ASSETS/privapp-permissions-pulse.xml"
chown root:root "$ASSETS" "$ASSETS/PulseDialer.apk" "$ASSETS/privapp-permissions-pulse.xml"
chmod 755 "$ASSETS"
chmod 644 "$ASSETS/PulseDialer.apk" "$ASSETS/privapp-permissions-pulse.xml"
chcon u:object_r:system_file:s0 "$ASSETS" "$ASSETS/PulseDialer.apk" "$ASSETS/privapp-permissions-pulse.xml" 2>/dev/null
APK_SRC="$ASSETS/PulseDialer.apk"
PERM_SRC="$ASSETS/privapp-permissions-pulse.xml"

# Drop the legacy root recorder daemon if it is still installed.
rm -f /data/adb/service.d/pulse_dialer_rec.sh

# ---------- 1) permissions dir: add privapp-permissions-pulse.xml ----------
PM="$MODDIR/mirror_perms"
umount "$PM" 2>/dev/null
rm -rf "$PM"
mkdir -p "$PM" || exit 0
mount -t tmpfs -o mode=0755 tmpfs "$PM" || { echo "tmpfs perms failed"; exit 0; }
chcon u:object_r:system_file:s0 "$PM" 2>/dev/null
perms_ok=1
for f in /system/etc/permissions/*; do
    n=${f##*/}
    [ -e "$f" ] || continue
    touch "$PM/$n" || { perms_ok=0; break; }
    "$HELPER" "$f" "$PM/$n" || { echo "perm bind fail $n"; perms_ok=0; break; }
done
if [ "$perms_ok" = 1 ]; then
    touch "$PM/privapp-permissions-pulse.xml"
    chmod 644 "$PM/privapp-permissions-pulse.xml"
    "$HELPER" "$PERM_SRC" "$PM/privapp-permissions-pulse.xml" || perms_ok=0
fi
orig_p=$(ls /system/etc/permissions | wc -l)
mir_p=$(ls "$PM" | wc -l)
echo "perms counts orig=$orig_p mirror=$mir_p ok=$perms_ok"
if [ "$perms_ok" = 1 ] && [ "$mir_p" -eq $((orig_p + 1)) ] && [ -f "$PM/privapp-permissions-pulse.xml" ]; then
    "$HELPER" "$PM" /system/etc/permissions || perms_ok=0
fi
if [ "$perms_ok" = 1 ] && [ -f /system/etc/permissions/privapp-permissions-pulse.xml ]; then
    echo "permissions overlay applied"
else
    echo "permissions overlay FAILED"
    perms_ok=0
fi

# ---------- 2) priv-app dir: add PulseDialer/PulseDialer.apk ----------
PA="$MODDIR/mirror_privapp"
umount "$PA" 2>/dev/null
rm -rf "$PA"
mkdir -p "$PA" || exit 0
mount -t tmpfs -o mode=0755 tmpfs "$PA" || { echo "tmpfs privapp failed"; exit 0; }
chcon u:object_r:system_file:s0 "$PA" 2>/dev/null
app_ok=1
for f in /system/priv-app/*; do
    n=${f##*/}
    [ -e "$f" ] || continue
    if [ -d "$f" ]; then mkdir -p "$PA/$n"; else touch "$PA/$n"; fi
    "$HELPER" "$f" "$PA/$n" || { echo "privapp bind fail $n"; app_ok=0; break; }
done
if [ "$app_ok" = 1 ]; then
    mkdir -p "$PA/PulseDialer"
    chmod 755 "$PA/PulseDialer"
    chcon u:object_r:system_file:s0 "$PA/PulseDialer" 2>/dev/null
    touch "$PA/PulseDialer/PulseDialer.apk"
    chmod 644 "$PA/PulseDialer/PulseDialer.apk"
    "$HELPER" "$APK_SRC" "$PA/PulseDialer/PulseDialer.apk" || app_ok=0
fi
orig_a=$(ls /system/priv-app | wc -l)
mir_a=$(ls "$PA" | wc -l)
echo "privapp counts orig=$orig_a mirror=$mir_a ok=$app_ok"
if [ "$app_ok" = 1 ] && [ "$mir_a" -eq $((orig_a + 1)) ] && [ -f "$PA/PulseDialer/PulseDialer.apk" ]; then
    "$HELPER" "$PA" /system/priv-app || app_ok=0
fi
if [ "$app_ok" = 1 ] && [ -f /system/priv-app/PulseDialer/PulseDialer.apk ]; then
    echo "priv-app overlay applied"
else
    echo "priv-app overlay FAILED"
    app_ok=0
fi

# ---------- 3) hide stock Google Dialer from /product/priv-app ----------
# The app is uninstalled for user 0; shadow its directory with an empty tmpfs
# before PackageManager scans /product so the package cannot come back.
GD=/product/priv-app/GoogleDialer
if [ -d "$GD" ]; then
    umount "$GD" 2>/dev/null
    if mount -t tmpfs -o mode=0755 tmpfs "$GD"; then
        chcon u:object_r:system_file:s0 "$GD" 2>/dev/null
        echo "GoogleDialer hidden: $(ls -A "$GD" | wc -l) entries"
    else
        echo "GoogleDialer hide FAILED"
    fi
else
    echo "GoogleDialer path absent (stock image already clean)"
fi

# PackageManager skips re-reading an APK whose folder looks older than its cached manifest, and the
# clock is still in 1970 here, so an updated Pulse would keep its old version and permissions.
rm -f /data/system/package_cache/*/PulseDialer-*

# ---------- 4) Only after both overlays verified, drop the /data/app copy ----------
# (PMS reconciles the existing package record to the system APK; signature and
# version match, so data/permissions/role are kept.)
if [ "$app_ok" = 1 ] && [ "$perms_ok" = 1 ]; then
    for d in /data/app/*/com.anas.pulsedialer-* /data/app/com.anas.pulsedialer-*; do
        [ -e "$d" ] || continue
        echo "removing data update dir: $d"
        rm -rf "$d"
    done
    rm -f /data/user/0/com.anas.pulsedialer/files/.rec_token 2>/dev/null
fi
exit 0
