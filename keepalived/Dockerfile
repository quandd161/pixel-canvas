# nginx that shares one address with others, see compose.ha.yml and compose.machine.yml.
FROM nginx:1.29-alpine
RUN apk add --no-cache keepalived
COPY keepalived.conf.template /etc/keepalived/
COPY --chmod=755 sees-others.sh /usr/local/bin/
# The image runs these scripts before it starts nginx.
COPY --chmod=755 start-keepalived.sh /docker-entrypoint.d/50-keepalived.sh
