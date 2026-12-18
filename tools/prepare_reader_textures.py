"""Prepare low-contrast, repeating reader assets from the CC0 ambientCG Paper001 photograph."""
from pathlib import Path
import argparse
from PIL import Image, ImageOps, ImageFilter


def prepare(source: Path, destination: Path) -> None:
    image = Image.open(source).convert("L")
    width, height = image.size
    image = image.crop(((width - height) // 2, 0, (width + height) // 2, height))
    image = image.resize((512, 512), Image.Resampling.LANCZOS)
    tile = Image.new("L", (1024, 1024))
    tile.paste(image, (0, 0))
    tile.paste(ImageOps.mirror(image), (512, 0))
    tile.paste(ImageOps.flip(image), (0, 512))
    tile.paste(ImageOps.flip(ImageOps.mirror(image)), (512, 512))
    texture = ImageOps.autocontrast(tile, cutoff=1)
    destination.mkdir(parents=True, exist_ok=True)
    xuan = ImageOps.colorize(texture, (232, 231, 222), (253, 252, 248))
    xuan.save(destination / "xuan.webp", quality=94, method=6)
    warm = Image.blend(texture, texture.filter(ImageFilter.GaussianBlur(14)), .45)
    parchment = ImageOps.colorize(warm, (202, 177, 137), (245, 230, 199))
    parchment.save(destination / "parchment.webp", quality=94, method=6)
    for path in destination.glob("*.webp"):
        print(path.name, path.stat().st_size)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path)
    parser.add_argument("destination", type=Path)
    args = parser.parse_args()
    prepare(args.source, args.destination)
