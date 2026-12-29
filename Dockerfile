# Expects linux/amd64/svigrum and linux/arm64/svigrum next to it, as laid out by CI: see .github/workflows.
FROM gcr.io/distroless/cc-debian13:nonroot@sha256:147226966a55b5d45e282d5c504872f2b0abcc2ef2a3a7eba44f8e175f872bdd
ARG TARGETPLATFORM
COPY --chmod=755 ${TARGETPLATFORM}/svigrum /usr/local/bin/svigrum
# Inside a container, only this address can be published. The proxy still refuses to start without
# a token or SVIGRUM_ALLOW_UNAUTHENTICATED_BIND=1.
ENV SVIGRUM_HOST=0.0.0.0
EXPOSE 8787
HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 CMD ["svigrum", "health"]
ENTRYPOINT ["svigrum"]
CMD ["proxy"]
