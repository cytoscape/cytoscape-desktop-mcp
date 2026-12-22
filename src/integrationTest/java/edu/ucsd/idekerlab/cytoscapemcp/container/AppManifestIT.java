package edu.ucsd.idekerlab.cytoscapemcp.container;

import java.io.File;
import java.util.jar.JarFile;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The packages the built app jar takes from the container. */
public class AppManifestIT {

    @Test
    public void importsJakartaRestAndServlet_andNoneOfTheirPredecessors() throws Exception {
        String appJar = System.getProperty("container.apps").split(File.pathSeparator)[0];
        try (JarFile jar = new JarFile(appJar)) {
            String imports = jar.getManifest().getMainAttributes().getValue("Import-Package");

            assertTrue(imports, imports.contains("jakarta.ws.rs;"));
            assertTrue(imports, imports.contains("jakarta.servlet;"));
            assertFalse(imports, imports.contains("javax.ws.rs"));
            assertFalse(imports, imports.contains("javax.servlet"));
        }
    }
}
