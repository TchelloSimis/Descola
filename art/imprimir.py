"""Print the six original plates. Requires rsvg-convert, Pillow and NumPy.
Run `python3 art/imprimir.py` or supply plate numbers to print one at a time.
"""
from io import BytesIO
from pathlib import Path
import subprocess
import sys

import numpy as np
from PIL import Image

ART = Path(__file__).resolve().parent
DRAWINGS = ART.parent / 'app/src/main/assets/drawings'


def print_block(n):
    # An oversampled, slightly uneven ink edge and a faint paper tooth. No
    # background, die-cut line, typeface, or illustration external to the plate.
    master = ART / f'{n}.svg'
    data = subprocess.check_output(['rsvg-convert', '-w', '1800', str(master)])
    plate = Image.open(BytesIO(data)).convert('RGBA')
    plate = plate.crop(plate.getbbox())
    factor = 1504 / max(plate.size)
    ink = Image.new('RGBA', (1536, 1536))
    tile = plate.resize(tuple(round(k * factor) for k in plate.size), Image.Resampling.LANCZOS)
    ink.paste(tile, ((ink.width - tile.width) // 2, (ink.height - tile.height) // 2))
    rng = np.random.default_rng(317 + n)

    def grain(width):
        a = rng.standard_normal((width, width), dtype=np.float32)
        return np.asarray(Image.fromarray(a).resize(ink.size, Image.Resampling.BICUBIC))

    def warp():
        return np.rint(.85 * grain(82) + .43 * grain(415) + .18 * grain(1536)).astype(np.int16)

    grid = np.arange(1536, dtype=np.int16)
    px = np.asarray(ink)[(grid[:, None] + warp()) % 1536, (grid + warp()) % 1536]
    ink = Image.fromarray(px).resize((768, 768), Image.Resampling.LANCZOS)
    rgba = np.array(ink)
    tooth = (2.8 * grain(768) + 2.35 * grain(332) + 1.65 * grain(97)).round().astype(np.int16)
    rgba[:, :, :3] = np.clip(rgba[:, :, :3] + tooth[:, :, None], 0, 255)
    rgba[rgba[:, :, 3] == 0] = 0
    rgba[rgba[:, :, 3] <= 5] = 0
    return Image.fromarray(rgba)


if __name__ == '__main__':
    DRAWINGS.mkdir(parents=True, exist_ok=True)
    for number in map(int, sys.argv[1:] or range(1, 7)):
        image = print_block(number)
        out = DRAWINGS / f'{number}.png'
        image.save(out)
        print(out.name, image.mode, image.size, image.getbbox(), out.stat().st_size, 'bytes')
