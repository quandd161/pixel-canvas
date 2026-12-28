"""Usage: log.py URL FROM. Leaves out the first FROM pixels of the history, and prints how many the rest has
and how many different positions. canvas.js never paints a position twice, so more pixels than positions
means that some were painted twice."""
import json
import sys
from urllib.request import urlopen

url, start = sys.argv[1] + "/api/history", int(sys.argv[2])
# The parameter goes around the cache of nginx, which may be a second old.
overview = json.load(urlopen(f"{url}?log"))
packed = []
# From the first chunk on: a chunk can have fewer pixels than its size, see History.java.
for chunk in range(-(-overview["pixels"] // overview["chunkSize"])):
    data = urlopen(f"{url}/{overview['id']}/{chunk}?log{overview['pixels']}").read()
    count = (len(data) - 8) // 7
    packed += [int.from_bytes(data[8 + 3 * i:11 + 3 * i]) for i in range(count)]
rest = packed[start:]
print(len(rest), len({value >> 4 for value in rest}))
