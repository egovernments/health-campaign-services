# Use an official Node runtime as a parent image
FROM node:22-trixie-slim@sha256:f0960f8dc047f358e3fb428f36ccba21732194fa5f0cac849f401e63e62fb9e6

ARG WORK_DIR

# Set the working directory in the container
WORKDIR /usr/src/app

# Copy source code first
COPY ${WORK_DIR}/. .

# Copy package.json and package-lock.json
COPY package*.json ./

# Install any dependencies
# npm is only needed to install; remove it so its bundled packages are not in the image
RUN npm install && rm -rf /usr/local/lib/node_modules/npm /usr/local/bin/npm /usr/local/bin/npx

# Set server port
ENV SERVER_PORT=8080

# Define the command to run your app using CMD which defines your runtime
CMD ["node", "server.js"]
