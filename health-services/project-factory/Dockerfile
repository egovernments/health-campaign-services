# Use Node.js base image with version 20
FROM node:22-trixie-slim@sha256:f0960f8dc047f358e3fb428f36ccba21732194fa5f0cac849f401e63e62fb9e6 AS build

# Set working directory
WORKDIR /app

# Set build arguments
ARG BRANCH_NAME
ARG ACTION_NUMBER
ARG COMMIT_ID
ARG WORK_DIR

# Set environment variables based on build arguments
ENV BRANCH_NAME=$BRANCH_NAME
ENV ACTION_NUMBER=$ACTION_NUMBER
ENV COMMIT_ID=$COMMIT_ID

# Remove heap limit: let Node.js use all available memory
ENV NODE_OPTIONS="--max-old-space-size=3072"

# Copy package.json and yarn.lock for reproducible installs. Build context is the repo root
# and the service dir is passed via WORK_DIR (matches build/maven/Dockerfile + generic build.yaml).
COPY ${WORK_DIR}/package.json ./
COPY ${WORK_DIR}/yarn.lock ./

# Install dependencies locked to yarn.lock versions
# npm is not used at runtime and its bundled packages carry open CVEs
RUN yarn install --frozen-lockfile && yarn cache clean && rm -rf /usr/local/lib/node_modules/npm /usr/local/bin/npm /usr/local/bin/npx

# Optionally, you can add a label with the commit ID
LABEL commit_id=$COMMIT_ID

# Copy the rest of the application code
COPY ${WORK_DIR}/ ./

# Expose the port your app runs on
EXPOSE 3000

# Start the app
CMD ["yarn", "prod"]
