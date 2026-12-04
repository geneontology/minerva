package org.geneontology.minerva;

import com.sun.net.httpserver.HttpServer;
import org.geneontology.minerva.curie.CurieHandler;
import org.geneontology.minerva.curie.DefaultCurieHandler;
import org.geneontology.minerva.test.TestOntology;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.semanticweb.owlapi.apibinding.OWLManager;
import org.semanticweb.owlapi.model.OWLOntology;
import org.semanticweb.owlapi.model.OWLOntologyCreationException;

import java.io.File;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.*;

/**
 * A model document handed to {@link CoreMolecularModelManager#importModel(String)}
 * must not make the server read other documents: no DTD, no entity, no import
 * of an ontology that is not already loaded.
 */
public class ImportModelNoExternalFetchTest {

    @ClassRule
    public static TemporaryFolder folder = new TemporaryFolder();
    private static final CurieHandler curieHandler = DefaultCurieHandler.getDefaultHandler();
    private static final String MARKER = "local-file-marker-7c1f";

    private static MolecularModelManager<Void> mmm;
    private static HttpServer server;
    private static String base;
    private static File localFile;
    private static final List<String> requested = new CopyOnWriteArrayList<>();

    @BeforeClass
    public static void setUp() throws Exception {
        File journal = folder.newFile();
        OWLOntology tbox = OWLManager.createOWLOntologyManager().loadOntologyFromOntologyDocument(
                ImportModelNoExternalFetchTest.class.getResourceAsStream("/go-mgi-signaling-test.obo"));
        mmm = new MolecularModelManager<Void>(tbox, curieHandler, "http://testmodel.geneontology.org/",
                journal.getAbsolutePath(), folder.getRoot().getAbsolutePath(),
                TestOntology.newJournalPath(folder.getRoot()), false);

        localFile = folder.newFile("local.txt");
        Files.write(localFile.toPath(), MARKER.getBytes(StandardCharsets.UTF_8));

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requested.add(path);
            String body;
            if (path.endsWith(".dtd")) {
                // The parameter-entity pattern: read a local file and put its
                // content into a system identifier that cannot be resolved.
                body = "<!ENTITY % file SYSTEM \"" + localFile.toURI() + "\">\n"
                        + "<!ENTITY % wrap \"<!ENTITY &#x25; send SYSTEM 'file:///nonexistent/%file;'>\">\n"
                        + "%wrap;\n%send;\n";
            } else {
                body = "<http://example.org/imported> a <http://www.w3.org/2002/07/owl#Ontology> .\n";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
    }

    @AfterClass
    public static void tearDown() {
        if (server != null) {
            server.stop(0);
        }
        if (mmm != null) {
            mmm.dispose();
        }
    }

    @Before
    public void clearRequests() {
        requested.clear();
    }

    private static void assertRejectedWithoutFetch(String document) {
        try {
            mmm.importModel(document);
            fail("The document should have been rejected");
        } catch (OWLOntologyCreationException e) {
            StringBuilder text = new StringBuilder();
            for (Throwable t = e; t != null; t = t.getCause()) {
                text.append(t).append('\n');
            }
            assertFalse("Local file content in the error: " + text, text.toString().contains(MARKER));
        }
        assertTrue("Requests were made: " + requested, requested.isEmpty());
    }

    @Test
    public void externalDtdIsNotLoaded() {
        assertRejectedWithoutFetch("<!DOCTYPE x SYSTEM '" + base + "/probe.dtd'><x/>");
    }

    @Test
    public void externalEntityIsNotResolved() {
        assertRejectedWithoutFetch("<?xml version=\"1.0\"?>\n"
                + "<!DOCTYPE rdf:RDF [ <!ENTITY e SYSTEM \"" + localFile.toURI() + "\"> ]>\n"
                + "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\""
                + " xmlns:owl=\"http://www.w3.org/2002/07/owl#\""
                + " xmlns:rdfs=\"http://www.w3.org/2000/01/rdf-schema#\">\n"
                + "<owl:Ontology rdf:about=\"http://model.geneontology.org/xxe1\">"
                + "<rdfs:comment>&e;</rdfs:comment></owl:Ontology>\n"
                + "</rdf:RDF>");
    }

    @Test
    public void lowerCaseDoctypeIsRejectedToo() {
        assertRejectedWithoutFetch("<!doctype x SYSTEM '" + base + "/probe.dtd'><x/>");
    }

    @Test
    public void unknownImportIsNotFetched() {
        assertRejectedWithoutFetch("@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
                + "<http://model.geneontology.org/imp1> a owl:Ontology ;\n"
                + "    owl:imports <" + base + "/other.ttl> .\n");
    }

    @Test
    public void localFileImportIsNotRead() {
        assertRejectedWithoutFetch("@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
                + "<http://model.geneontology.org/imp2> a owl:Ontology ;\n"
                + "    owl:imports <" + localFile.toURI() + "> .\n");
    }

    @Test
    public void plainModelStillImports() throws Exception {
        ModelContainer blank = mmm.generateBlankModel(null);
        String exported = mmm.exportModel(blank);
        mmm.unlinkModel(blank.getModelId());
        ModelContainer imported = mmm.importModel(exported);
        assertEquals(blank.getModelId(), imported.getModelId());
        assertTrue(requested.isEmpty());
    }
}
