# Trustlink internet server (relay). Lets devices on different networks join one meeting.
# It only passes along data that is already locked with the room code; it never sees the code.
FROM eclipse-temurin:17-jdk AS build
WORKDIR /src
COPY TrustlinkRelay.java RelayLink.java WebSocket.java Room.java SecureChannel.java ./
RUN mkdir out && javac -d out *.java

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /src/out /app/classes
ENV PORT=8080
EXPOSE 8080
CMD ["java", "-Xmx256m", "-cp", "/app/classes", "app.kinet.test.TrustlinkRelay"]
