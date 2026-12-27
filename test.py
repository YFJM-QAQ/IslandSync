import socket
import json
s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
s.bind(("0.0.0.0", 55555))
print("listening 55555 ...")
while True:
    data, addr = s.recvfrom(2048)
    print(addr, "->", json.loads(data.decode("utf-8")))