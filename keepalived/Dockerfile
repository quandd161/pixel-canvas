# nginx that shares one address with a second nginx, see compose.ha.yml.
FROM nginx:1.29-alpine
RUN apk add --no-cache keepalived
COPY keepalived.conf /etc/keepalived/keepalived.conf
# The image runs these scripts before it starts nginx.
COPY --chmod=755 start-keepalived.sh /docker-entrypoint.d/50-keepalived.sh
