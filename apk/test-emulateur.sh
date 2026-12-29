#!/bin/bash
# Test automatique de l'APK sur un émulateur Android (lancé par GitHub Actions).
# Vérifie : ouverture, lecture du direct, lecture en arrière-plan et écran éteint, notification, arrêt.
set -u
PKG=fr.almeldawy.quranradio
APK=${1:-Radio-Coran.apk}
OUT=resultats-test
mkdir -p $OUT
ok=0; ko=0
res() { if [ "$2" = 0 ]; then echo "OK    $1"; ok=$((ok+1)); else echo "ÉCHEC $1"; ko=$((ko+1)); fi; echo "$1 : $([ "$2" = 0 ] && echo OK || echo ÉCHEC)" >> $OUT/rapport.txt; }
shot() { adb exec-out screencap -p > $OUT/$1.png; }
playing() { adb shell dumpsys media_session | grep -q "state=PlaybackState {state=3\|state=PLAYING"; }
service_up() { adb shell dumpsys activity services $PKG | grep -q "RadioService"; }
ui() { python3 apk/cdp.py "$1"; }

adb logcat -c
adb install -r "$APK"; res "Installation de l'APK" $?
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null
adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 12
shot 1-ouverture
PID=$(adb shell pidof $PKG | tr -d '\r'); [ -n "$PID" ]; res "L'application démarre" $?
adb forward tcp:9222 localabstract:webview_devtools_remote_$PID >/dev/null
ui "typeof window.AndroidRadio" | tee $OUT/bridge.txt | grep -q object; res "Le lecteur Android est relié à la page" $?
ui "document.body.classList.contains('actif')" | grep -q false; res "Bouton Lecture affiché" $?

python3 apk/tap.py | tee -a $OUT/appuis.txt
for i in $(seq 1 25); do playing && break; sleep 2; done
playing; res "Lecture du direct (son en cours)" $?
sleep 5; shot 2-lecture
ui "document.body.classList.contains('playing')" | grep -q true; res "Bouton Pause affiché pendant la lecture" $?
adb shell dumpsys audio | grep -iE "AudioPlaybackConfiguration.*(started|state:started)" | head -3 > $OUT/audio.txt
grep -qi started $OUT/audio.txt; res "Android confirme une sortie audio active" $?

# Notification
adb shell cmd statusbar expand-notifications; sleep 3; shot 3-notification
adb shell dumpsys notification --noredact | grep -A3 "pkg=$PKG" | head -20 > $OUT/notification.txt
grep -q "pkg=$PKG" $OUT/notification.txt; res "Notification de lecture présente" $?
adb shell cmd statusbar collapse; sleep 1

# Arrière-plan
adb shell input keyevent KEYCODE_HOME; sleep 30
playing && service_up; res "Lecture continue en arrière-plan (30 s)" $?
# Écran éteint
adb shell input keyevent KEYCODE_SLEEP; sleep 45
playing; res "Lecture continue écran éteint (45 s)" $?
adb shell input keyevent KEYCODE_WAKEUP; sleep 2; adb shell wm dismiss-keyguard; sleep 2
shot 4-ecran-verrouillage

# Retour dans l'appli : l'affichage doit indiquer la lecture en cours
adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 4
PID=$(adb shell pidof $PKG | tr -d '\r'); adb forward tcp:9222 localabstract:webview_devtools_remote_$PID >/dev/null
ui "document.body.classList.contains('playing')" | grep -q true; res "Réouverture : l'appli affiche la lecture en cours" $?
shot 5-reouverture

# Rotation de l'écran pendant l'écoute
adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 1; sleep 5
shot 5b-paysage
playing && ui "document.body.classList.contains('playing')" | grep -q true; res "Rotation de l'écran : l'écoute et l'affichage continuent" $?
adb shell settings put system user_rotation 0; sleep 4

# Coupure du réseau pendant l'écoute, puis retour du réseau
adb shell svc wifi disable; adb shell svc data disable
# (le son continue d'abord quelques dizaines de secondes grâce à la mémoire tampon)
vu=1; for i in $(seq 1 45); do adb shell dumpsys media_session | grep -qE "state=PlaybackState \{state=(6|BUFFERING)" && { vu=0; break; }; sleep 2; done
res "Coupure du réseau : l'appli passe en reconnexion" $vu
sleep 60   # coupure longue (tunnel, métro) : l'appli doit patienter sans abandonner
service_up; res "Coupure longue : l'appli attend le réseau sans abandonner" $?
adb logcat -d | grep -q "En attente du réseau"; res "Coupure longue : attente du réseau détectée (sans épuiser les essais)" $?
adb shell svc wifi enable; adb shell svc data enable
for i in $(seq 1 45); do playing && break; sleep 2; done
playing; res "Retour du réseau : le direct reprend tout seul" $?

# Arrêt depuis l'appli
PID=$(adb shell pidof $PKG | tr -d '\r'); adb forward tcp:9222 localabstract:webview_devtools_remote_$PID >/dev/null
python3 apk/tap.py | tee -a $OUT/appuis.txt; sleep 4
! playing; res "Arrêt : le son s'arrête" $?
! service_up; res "Arrêt : le service et la notification disparaissent" $?
ui "document.body.classList.contains('actif')" | grep -q false; res "Arrêt : bouton Lecture réaffiché" $?
shot 6-arret
sleep 2
# verrous ACTIFS seulement (pas l'historique)
adb shell dumpsys power | sed -n '/^Wake Locks: size/,/^$/p' | grep -iE "ExoPlayer|RadioCoran" > $OUT/verrous.txt
adb shell dumpsys wifi | sed -n '/Locks held:/,/^$/p' | grep -iE "ExoPlayer|RadioCoran" >> $OUT/verrous.txt
[ ! -s $OUT/verrous.txt ]; res "Arrêt : plus aucun verrou d'énergie (processeur, Wi-Fi) gardé" $?

# Arrêt depuis la notification
python3 apk/tap.py | tee -a $OUT/appuis.txt
for i in $(seq 1 25); do playing && break; sleep 2; done
adb shell cmd statusbar expand-notifications; sleep 3; shot 7-notification-avant-arret
# Android 13+ : le lecteur multimédia de la barre de notifications affiche un bouton Pause (= arrêt du direct)
python3 apk/tap.py "Pause" | tee -a $OUT/appuis.txt || python3 apk/tap.py "Arrêter" | tee -a $OUT/appuis.txt
sleep 3; shot 8-notification-apres-arret; adb shell cmd statusbar collapse; sleep 1
! playing && ui "document.body.classList.contains('actif')" | grep -q false; res "Arrêt depuis le lecteur de la barre de notifications" $?

# Minuterie : la radio doit s'arrêter seule, écran éteint
adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 3
PID=$(adb shell pidof $PKG | tr -d '\r'); adb forward tcp:9222 localabstract:webview_devtools_remote_$PID >/dev/null
python3 apk/tap.py | tee -a $OUT/appuis.txt
for i in $(seq 1 25); do playing && break; sleep 2; done
adb shell dumpsys window | grep -q "KEEP_SCREEN_ON"; res "Écran maintenu allumé pendant l'écoute" $?
python3 apk/tap.py "Arrêt automatique désactivé, toucher pour régler" | tee -a $OUT/appuis.txt; sleep 2; shot 8b-minuterie
ui "AndroidRadio.getTimer() > 800000 && document.getElementById('minuterieTexte').textContent === '15 min'" | grep -q true; res "Minuterie : 15 min transmises au lecteur Android" $?
ui "AndroidRadio.setTimer(30000)" >/dev/null
adb shell input keyevent KEYCODE_SLEEP; sleep 10
playing; res "Minuterie : la radio joue encore avant la fin" $?
sleep 40
! playing && ! service_up; res "Minuterie : arrêt automatique écran éteint" $?
adb shell input keyevent KEYCODE_WAKEUP; sleep 2; adb shell wm dismiss-keyguard; sleep 3
ui "document.body.classList.contains('actif')" | grep -q false; res "Minuterie : l'affichage revient à l'arrêt" $?
adb shell dumpsys window | grep -iE "statusBars|navigationBars" | grep -i "visible" | head -8 > $OUT/barres.txt

# Version publiée (compilation « release ») : installation par-dessus et essai rapide
REL=${2:-}
if [ -n "$REL" ] && [ -f "$REL" ]; then
  adb install -r "$REL"; res "APK publié : installation par-dessus la version de test" $?
  adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 10; shot 9-apk-publie
  python3 apk/tap.py | tee -a $OUT/appuis.txt
  for i in $(seq 1 25); do playing && break; sleep 2; done
  playing; res "APK publié : lecture du direct" $?
  python3 apk/tap.py | tee -a $OUT/appuis.txt; sleep 4
  ! playing && ! service_up; res "APK publié : arrêt" $?
fi

adb logcat -d > $OUT/logcat.txt
# plantages de l'appli seulement (pas ceux des outils de test comme uiautomator)
grep -A2 "FATAL EXCEPTION" $OUT/logcat.txt | grep -B1 "Process: $PKG" > $OUT/plantages.txt
[ ! -s $OUT/plantages.txt ]; res "Aucun plantage dans le journal Android" $?
grep -E "RadioService|Capacitor/Console|chromium" $OUT/logcat.txt | tail -80 > $OUT/journal-appli.txt
echo "----- media_session -----"; adb shell dumpsys media_session | grep -A3 -i "$PKG" | head -30
echo "----- journal de l'appli -----"; grep -E "RadioService|MediaFocusControl|NuPlayer|GenericSource|Capacitor/Console|AudioTrack|FATAL|AndroidRuntime|at fr\.|at android\.media" $OUT/logcat.txt | tail -150
echo; echo "Résultat : $ok réussis, $ko échecs" | tee -a $OUT/rapport.txt
[ $ko = 0 ]
