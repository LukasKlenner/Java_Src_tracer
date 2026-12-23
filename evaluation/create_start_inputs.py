"""
Create the start inputs of the MutantBench benchmarks: benchmarks/mutantBench/<Name>/fuzzing.json with
  max_len       longest input Jazzer may create
  start_inputs  10 random valid inputs (hex) Jazzer starts from, the same for every mutant of the program
An input is valid if it is long enough for the harness; all of its bytes are random.

The files are part of the benchmark definition. Running this script again creates the same ones; after changing a
length below, all mutants of that program must be evaluated again.

Usage: python create_start_inputs.py
"""

import json
import random

from common import fuzzing_file

RANDOM_STATE = 1
INPUTS_PER_PROGRAM = 10

# shortest and longest input in bytes, as read by the harness
INPUT_LENGTHS = {
    "MBBubble": (5, 5),
    "MBDay": (4, 4),
    "MBDefroster": (7, 7),
    "MBGcd": (2, 2),
    "MBInsert": (1, 1),
    "MBMid": (3, 3),
    "MBMin": (2, 2),
    "MBTriangle": (3, 3),
    # one byte per array element
    "MBBubbleSort": (0, 4),
    "MBQuickSort": (0, 4),
    # two arguments, then one byte per array element
    "MBLastIndexOf": (2, 6),
    "MBSubarray": (2, 6),
}


def random_inputs(name, shortest, longest):
    rng = random.Random("%s %d" % (name, RANDOM_STATE))
    inputs = []
    while len(inputs) < INPUTS_PER_PROGRAM:
        candidate = rng.randbytes(rng.randint(shortest, longest)).hex()
        if candidate not in inputs:
            inputs.append(candidate)
    return inputs


def main():
    for name, (shortest, longest) in INPUT_LENGTHS.items():
        content = {"max_len": longest, "start_inputs": random_inputs(name, shortest, longest)}
        with open(fuzzing_file(name), "w", encoding="utf-8", newline="\n") as f:
            json.dump(content, f, indent=2)
        print("%s: %s" % (name, " ".join(content["start_inputs"])))


if __name__ == "__main__":
    main()
