package io.nexusintelligence.m00.licensing;

import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.Map;

@Path("/api/v1/license")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
public class LicensingResource {

    @Inject
    LicensingService licensingService;

    @GET
    @Path("/status")
    public Response status() {
        return Response.ok(licensingService.getCurrentStatus()).build();
    }

    @GET
    @Path("/fingerprint")
    public Response fingerprint() {
        return Response.ok(Map.of("hostFingerprint", licensingService.getHostFingerprint())).build();
    }

    @POST
    @Path("/activate")
    public Response activate(Map<String, String> body,
                             @HeaderParam("X-Nexus-Actor") @DefaultValue("admin@nexus.local") String actor) {
        String envelope = body.get("licenseContent");
        if (envelope == null || envelope.isBlank()) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "Debe proporcionar el contenido del archivo .nlic")).build();
        }
        Map<String, Object> result = licensingService.activateLicense(envelope, actor);
        if (!Boolean.TRUE.equals(result.get("valid"))) {
            return Response.status(Response.Status.BAD_REQUEST).entity(result).build();
        }
        return Response.ok(result).build();
    }
}
