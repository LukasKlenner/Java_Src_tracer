"""
Create the start inputs of the MutantBench benchmarks: benchmarks/mutantBench/<Name>/fuzzing.json with
  max_len       longest input Jazzer may create, in bytes
  start_inputs  two basic inputs (hex) Jazzer starts from, the same for every mutant of the program:
                the longest input with all values 0, and the longest input with the values 1, 2, 3, ...

Most harnesses read one int value from every four bytes (big-endian); Day and Defroster read single bytes. The start
inputs only make sure that Jazzer begins with inputs the harness accepts; finding the other values is left to it.

The files are part of the benchmark definition. Running this script again creates the same ones; after changing a
length below, all mutants of that program must be evaluated again.

Usage: python create_start_inputs.py [--array-elements N]   (largest array of the array programs, default 6)
"""

import argparse
import json

from common import fuzzing_file

ARRAY_ELEMENTS = 6

# largest number of values the harness reads ("array": the largest array, see --array-elements), and the size of
# one value in bytes
INPUT_VALUES = {
    "MBBubble": (5, 4),
    "MBDay": (4, 1),
    "MBDefroster": (7, 1),
    "MBInsert": (1, 4),
    "MBMid": (3, 4),
    "MBMin": (2, 4),
    "MBTriangle": (3, 4),
    # array elements
    "MBBubbleSort": ("array", 4),
    "MBQuickSort": ("array", 4),
    # two arguments, then array elements
    "MBLastIndexOf": ("2 + array", 4),
    "MBSubarray": ("2 + array", 4),
}


def encode(values, size):
    return b"".join(v.to_bytes(size, "big", signed=True) for v in values).hex()


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--array-elements", type=int, default=ARRAY_ELEMENTS)
    args = parser.parse_args()
    for name, (count, size) in INPUT_VALUES.items():
        if count == "array":
            count = args.array_elements
        elif count == "2 + array":
            count = 2 + args.array_elements
        start_inputs = [encode([0] * count, size), encode(range(1, count + 1), size)]
        content = {"max_len": count * size, "start_inputs": start_inputs}
        with open(fuzzing_file(name), "w", encoding="utf-8", newline="\n") as f:
            json.dump(content, f, indent=2)
        print("%s: %s" % (name, " ".join(start_inputs)))


if __name__ == "__main__":
    main()
