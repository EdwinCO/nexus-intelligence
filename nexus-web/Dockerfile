FROM node:26-alpine AS build
WORKDIR /app
COPY package.json ./
RUN npm install
COPY . .
RUN npm run build

FROM nginx:1.29-alpine
RUN apk add --no-cache openssl && mkdir -p /etc/nginx/certs
COPY --from=build /app/dist /usr/share/nginx/html
COPY nginx.conf /etc/nginx/conf.d/default.conf
EXPOSE 80 443
CMD ["/bin/sh", "-c", "TLS_PORT=${NEXUS_WEB_TLS_PORT:-443}; if [ \"$TLS_PORT\" = \"443\" ]; then SUF=''; else SUF=\":$TLS_PORT\"; fi; sed -i \"s|__TLS_PORT_SUFFIX__|$SUF|g\" /etc/nginx/conf.d/default.conf; if [ ! -f /etc/nginx/certs/tls.crt ] || [ ! -f /etc/nginx/certs/tls.key ]; then openssl req -x509 -nodes -days 365 -newkey rsa:2048 -keyout /etc/nginx/certs/tls.key -out /etc/nginx/certs/tls.crt -subj '/CN=nexus-intelligence.local'; fi && exec nginx -g 'daemon off;'"]
