import base64
import gzip
import struct
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "pi" / "knn.dat"
OUTPUT = ROOT / "pi" / "KnnSeed.java"
MAGIC = 0x50424B4E
FEATURE_COUNT = 5


def read_samples(data, offset, version, count):
    samples = []
    for _ in range(count):
        if version == 1:
            values = struct.unpack_from(">5d", data, offset)
            offset += 40
            guess_factor = struct.unpack_from(">d", data, offset)[0]
            offset += 8
        else:
            values = struct.unpack_from(">5f", data, offset)
            offset += 20
            guess_factor = struct.unpack_from(">f", data, offset)[0]
            offset += 4
        sequence = struct.unpack_from(">q", data, offset)[0]
        offset += 8
        samples.append((values, guess_factor, sequence))
    return samples, offset


def main():
    source = SOURCE.read_bytes()
    magic, version, sample_number, enemy_count = struct.unpack_from(">IIqI", source)
    if magic != MAGIC or version not in (1, 2):
        raise ValueError("Unsupported KNN seed format.")

    compact = bytearray(struct.pack(">IIqI", MAGIC, 2, sample_number, enemy_count))
    offset = 20
    for _ in range(enemy_count):
        name_length = struct.unpack_from(">H", source, offset)[0]
        offset += 2
        name = source[offset:offset + name_length]
        offset += name_length
        sample_count = struct.unpack_from(">I", source, offset)[0]
        offset += 4
        samples, offset = read_samples(source, offset, version, sample_count)
        compact.extend(struct.pack(">H", name_length))
        compact.extend(name)
        compact.extend(struct.pack(">I", sample_count))
        for values, guess_factor, sequence in samples:
            compact.extend(struct.pack(">5ffq", *values, guess_factor, sequence))

    if offset != len(source):
        raise ValueError("Unexpected trailing bytes in KNN seed.")

    encoded = base64.b64encode(gzip.compress(compact, compresslevel=9, mtime=0))
    chunks = [encoded[i:i + 100].decode("ascii")
              for i in range(0, len(encoded), 100)]
    literals = "\n".join(
        ("        " if index == 0 else "        + ") + f'"{chunk}"'
        for index, chunk in enumerate(chunks)
    )
    OUTPUT.write_text(
        "package pi;\n\n"
        "import java.io.ByteArrayInputStream;\n"
        "import java.io.IOException;\n"
        "import java.io.InputStream;\n"
        "import java.util.Base64;\n"
        "import java.util.zip.GZIPInputStream;\n\n"
        "final class KnnSeed {\n"
        "    private static final String ENCODED =\n"
        f"{literals};\n\n"
        "    private KnnSeed() {\n"
        "    }\n\n"
        "    static InputStream open() throws IOException {\n"
        "        byte[] model = Base64.getDecoder().decode(ENCODED);\n"
        "        return new GZIPInputStream(new ByteArrayInputStream(model));\n"
        "    }\n"
        "}\n",
        encoding="ascii",
    )
    print(f"Generated {OUTPUT.name}: {len(compact)} model bytes, "
          f"{len(encoded)} encoded characters.")


if __name__ == "__main__":
    main()
