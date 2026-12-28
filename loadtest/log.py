"""Usage: log.py URL FROM. Reads the log from pixel number FROM on, and prints how many pixels it has and
how many different positions. canvas.js never paints a position twice, so more pixels than positions
means that some were written twice."""
import json
import sys
from urllib.request import urlopen

url, start = sys.argv[1] + "/api/history", int(sys.argv[2])
# The parameter goes around the cache of nginx, which may be a second old.
overview = json.load(urlopen(f"{url}?log"))
size = overview["chunkSize"]
packed = []
for chunk in range(start // size, -(-overview["pixels"] // size)):
    data = urlopen(f"{url}/{overview['id']}/{chunk}?log{overview['pixels']}").read()
    count = (len(data) - 8) // 7  # see History.java
    packed += [int.from_bytes(data[8 + 3 * i:11 + 3 * i]) for i in range(count)][max(0, start - chunk * size):]
print(len(packed), len({value >> 4 for value in packed}))
