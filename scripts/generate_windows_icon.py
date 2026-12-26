"""Generate Windows and Swing icons from the original Falcon logo. Requires Pillow."""

import base64
from io import BytesIO
from pathlib import Path
import struct
from xml.etree import ElementTree

from PIL import Image


SIZES = (16, 24, 32, 48, 64, 128, 256)
SCRIPT_DIR = Path(__file__).resolve().parent
IMAGES = SCRIPT_DIR.parent / "src/main/resources/images"


def main():
    svg = ElementTree.parse(IMAGES / "falcon_logo.svg")
    embedded = svg.find("{http://www.w3.org/2000/svg}image").attrib["href"]
    media_type, data = embedded.split(",", 1)
    if media_type != "data:image/png;base64":
        raise ValueError("Falcon logo must contain the original PNG artwork")

    source = Image.open(BytesIO(base64.b64decode(data))).convert("RGBA")
    alpha = source.getchannel("A")
    artwork = source.crop(alpha.point(lambda value: 255 if value >= 16 else 0).getbbox())
    print(f"Original {source.size}; cropped artwork {artwork.size}")

    swing = IMAGES / "windows-icon"
    swing.mkdir(exist_ok=True)
    windows = SCRIPT_DIR / "resources"
    windows.mkdir(exist_ok=True)

    directory = bytearray(struct.pack("<HHH", 0, 1, len(SIZES)))
    frames = bytearray()
    for size in SIZES:
        scale = round(size * 0.88) / max(artwork.size)
        dimensions = tuple(round(length * scale) for length in artwork.size)
        logo = artwork.resize(dimensions, Image.Resampling.LANCZOS)
        canvas = Image.new("RGBA", (size, size))
        canvas.paste(logo, tuple((size - length) // 2 for length in dimensions))
        path = swing / f"{size}.png"
        canvas.save(path, optimize=True)

        png = path.read_bytes()
        offset = 6 + 16 * len(SIZES) + len(frames)
        directory.extend(struct.pack("<BBBBHHII", size % 256, size % 256, 0, 0, 1, 32, len(png), offset))
        frames.extend(png)

    (windows / "Falcon.ico").write_bytes(directory + frames)


if __name__ == "__main__":
    main()
