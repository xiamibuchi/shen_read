# Archive engine fixtures

RAR compatibility fixtures are uudecoded, otherwise unmodified, from libarchive:
https://github.com/libarchive/libarchive/tree/7219b0134d771dc4b51bf86b4d01761b87398b1b/libarchive/test

- rar4-compressed.rar: test_read_format_rar_compress_normal.rar.uu
- rar5-solid.rar: test_read_format_rar5_multiple_files_solid.rar.uu
- rar5-unicode.rar: test_read_format_rar5_unicode.rar.uu (contains links; deliberately rejected)
- rar5-encrypted.rar: test_read_format_rar5_solid_encrypted.rar.uu
- rar4-volume.rar: test_read_format_rar_multivolume.part0001.rar.uu
- rar5-symlink.rar: test_read_format_rar5_symlink.rar.uu

See COPYING-libarchive.txt for upstream terms. These are tests only and are never
packaged in the production app. They are not evidence that every RAR variant works.

The `pages*.7z` and `pages.rar` fixtures live in [sharedAssets](../../sharedAssets/archive-fixtures)
and are used by the app, archive and data module tests. They contain three generated
500 × 1000 PNGs: magenta (1.png), green (2.png) and blue (10.png). The RAR4 uses stored
entries; the 7z variants use LZMA2 at mx=5 and cover solid, non-solid, encrypted data
and encrypted headers. The test password is fixture-password; the app deliberately
does not prompt for it or decrypt. To regenerate them, run
[GenerateComicFixtures.ps1](../../../../../../app/src/androidTest/fixtures/GenerateComicFixtures.ps1)
from the repository root. These are test assets only.

stress-solid.7z is application-owned synthetic data: 128 entries of 256 KiB,
each repeating an 8 KiB deterministic pattern, packed as one solid LZMA2 block
with an 8 MiB dictionary. It expands to 32 MiB and tests decoder cursor reuse,
backward seeks and cancellation. Performance documentation also measures a
separate 32 MiB incompressible corpus; that large generated file is not shipped.
