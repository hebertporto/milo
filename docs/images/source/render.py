# Renders the images of the README. From the repository root: python3 -m http.server 8099, then python3 docs/images/source/render.py
# Needs: pip install playwright && playwright install chromium. CHROMIUM may point to a browser that is already installed.
import os
from playwright.sync_api import sync_playwright

ROOT = 'http://127.0.0.1:8099'
HERE = os.path.dirname(os.path.abspath(__file__))
with sync_playwright() as p:
    b = p.chromium.launch(executable_path=os.environ.get('CHROMIUM'))
    for name, w, h in (('hero', 1200, 540), ('data-flow', 1200, 860)):
        page = b.new_page(viewport={'width': w, 'height': h}, device_scale_factor=2)
        page.goto(f'{ROOT}/docs/images/source/{name}.html')
        page.wait_for_timeout(700)
        page.screenshot(path=os.path.join(HERE, '..', name + '.png'))
    b.close()
