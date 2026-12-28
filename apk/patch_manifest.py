# Ajoute au manifeste Android les autorisations et le service de lecture en arrière-plan.
import re, sys
p = sys.argv[1]
s = open(p, encoding='utf-8').read()
perms = ['android.permission.FOREGROUND_SERVICE', 'android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK',
         'android.permission.WAKE_LOCK', 'android.permission.POST_NOTIFICATIONS',
         'android.permission.ACCESS_NETWORK_STATE', 'android.permission.INTERNET']
# toutes les autorisations regroupées AVANT <application> (ordre recommandé par Android Lint)
s = re.sub(r'\s*<uses-permission android:name="android\.permission\.(INTERNET|ACCESS_NETWORK_STATE)" />', '', s)
add = ''.join(f'    <uses-permission android:name="{x}" />\n' for x in perms if x not in s)
s = s.replace('    <application', add + '    <application', 1)
svc = ('        <service android:name="fr.almeldawy.quranradio.RadioService" android:exported="false"\n'
       '            android:foregroundServiceType="mediaPlayback" />\n')
if 'networkSecurityConfig' not in s:
    s = s.replace('<application', '<application\n        android:networkSecurityConfig="@xml/network_security_config"', 1)
s = s.replace('    </application>', svc + '    </application>', 1)
open(p, 'w', encoding='utf-8').write(s)
print(s)
