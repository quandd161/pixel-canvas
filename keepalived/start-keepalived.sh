#!/bin/sh
# Without keepalived this container is no spare. So nginx (process 1) stops too, and an alert tells.
(keepalived --dont-fork --log-console; kill -TERM 1) &
