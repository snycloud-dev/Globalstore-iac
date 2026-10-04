FROM nginx:alpine

LABEL org.opencontainers.image.title="globalstore-checkout"
LABEL org.opencontainers.image.description="Globalstore checkout microservice (mock payment form + confirmation)"

COPY default.conf /etc/nginx/conf.d/default.conf
COPY index.html   /usr/share/nginx/html/index.html

EXPOSE 8082

HEALTHCHECK --interval=30s --timeout=3s --start-period=5s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8082/health | grep -q OK || exit 1

CMD ["nginx", "-g", "daemon off;"]
