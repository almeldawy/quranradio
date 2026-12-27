# Appuie sur un bouton (par défaut Lecture/Arrêt) comme un vrai doigt (via l'arbre d'accessibilité d'Android).
# Si le bouton n'est pas trouvé dans l'arbre, on clique par JavaScript (secours, signalé).
import re, subprocess, sys, os
LABELS = [sys.argv[1]] if len(sys.argv) > 1 else ['Écouter la radio', 'Arrêter la radio', 'Lecture / Arrêt']
LABEL = LABELS[0]
def sh(*a): return subprocess.run(['adb', 'shell', *a], capture_output=True, text=True).stdout
for _ in range(3):
    sh('uiautomator', 'dump', '/sdcard/ui.xml')
    xml = sh('cat', '/sdcard/ui.xml')
    m = re.search(r'(?:content-desc|text)="(?:' + '|'.join(map(re.escape, LABELS)) + r')"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
    if m:
        x1, y1, x2, y2 = map(int, m.groups())
        sh('input', 'tap', str((x1 + x2) // 2), str((y1 + y2) // 2))
        print(f'appui réel en {(x1 + x2) // 2},{(y1 + y2) // 2}')
        sys.exit(0)
print('bouton « ' + LABEL + ' » absent de l\'arbre d\'accessibilité')
if len(sys.argv) > 1: sys.exit(1)
print('clic JavaScript (secours)')
subprocess.run([sys.executable, os.path.join(os.path.dirname(__file__), 'cdp.py'), "document.getElementById('masterPlayBtn').click()"])
