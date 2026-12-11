package eu.ehri_project.ehri_kg

import eu.ehri_project.ehri_kg.graphql.GraphQLClient
import eu.ehri_project.ehri_kg.model.EHRIEvent
import eu.ehri_project.ehri_kg.sparql.SparqlDatasetQueryProcessor
import eu.ehri_project.ehri_kg.support.testProcessor
import org.apache.commons.csv.CSVFormat
import org.apache.commons.csv.CSVParser
import org.apache.jena.query.*
import org.apache.jena.rdf.model.Model
import org.apache.jena.riot.Lang
import org.apache.jena.riot.RDFDataMgr
import org.apache.jena.riot.ResultSetMgr
import org.apache.jena.riot.resultset.ResultSetLang
import org.apache.jena.sparql.algebra.Algebra
import org.apache.jena.sparql.algebra.Op
import org.apache.jena.sparql.algebra.OpAsQuery
import org.apache.jena.sparql.algebra.TransformCopy
import org.apache.jena.sparql.algebra.Transformer
import org.apache.jena.sparql.algebra.op.OpGraph
import org.apache.jena.sparql.algebra.op.OpService
import org.apache.jena.sparql.resultset.ResultSetCompare
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * Runs a set of competency questions against a KG built from mock GraphQL responses,
 * comparing their results with what we expect.
 *
 * Links that aren't mapped from the Portal, such as those to CDEC, are added from extras/.
 *
 * The KG is written to build/e2e/kg.ttl for inspection.
 */
class CompetencyQuestionsTest {

    companion object {
        val examplesDir = File("src/test/resources/example")

        /** Adds the data of the mock federated query endpoints to [dataset], as named graphs. */
        private fun withServices(dataset: Dataset) = dataset.apply {
            addNamedModel("https://dbpedia.org/sparql/", RDFDataMgr.loadModel("$examplesDir/services/dbpedia.ttl"))
            addNamedModel("http://lod.xdams.org/sparql", RDFDataMgr.loadModel("$examplesDir/services/cdec.ttl"))
        }

        /** The KG generated from the example GraphQL responses, with the mock federated query endpoints. */
        val store = SparqlDatasetQueryProcessor(withServices(DatasetFactory.create()))

        /** The example KG, which the generated KG should match, with the mock federated query endpoints. */
        val exampleDataset: Dataset = withServices(DatasetFactory.create(RDFDataMgr.loadModel("$examplesDir/example.ttl")))

        /** Processes each entity in graphql/events.csv as a create event, with the response in graphql/<id>.json. */
        val reports = run {
            val graphQL = GraphQLClient { event, _ -> File(examplesDir, "graphql/${event.id}.json").readText() }
            val processor = testProcessor(createTempDirectory().toFile(), graphQL, store)
            readCsv("graphql/events.csv")
                .map { EHRIEvent("e2e", "create-event", "2026-01-01T00:00:00Z", it.getValue("id"), it.getValue("type")) }
                .map(processor::processEvent)
        }

        val processingErrors = reports
            .filter { it.errors.isNotEmpty() }
            .map { "${it.receivedEvent.id}: ${it.errors.lineSequence().first()}" }

        init {
            // Links that aren't mapped from the Portal, added alongside the mapped data as the batch conversion does
            store.dataset.defaultModel.add(RDFDataMgr.loadModel("$examplesDir/extras/linksToCDECPeople.ttl"))
            File("build/e2e").mkdirs()
            File("build/e2e/kg.ttl").outputStream().use { RDFDataMgr.write(it, store.dataset.defaultModel, Lang.TURTLE) }
        }

        fun readCsv(path: String): List<Map<String, String>> =
            CSVParser.parse(File(examplesDir, path), Charsets.UTF_8, CSVFormat.DEFAULT.withFirstRecordAsHeader())
                .use { parser -> parser.records.map { it.toMap() } }

        val competencyQuestions = readCsv("competency_questions.csv").filter { !it["SPARQL"].isNullOrBlank() }

        /** Queries the mock endpoints' named graphs in place of the remote services that SERVICE clauses query. */
        private val servicesAsGraphs = object : TransformCopy() {
            override fun transform(opService: OpService, subOp: Op): Op = OpGraph(opService.service, subOp)
        }

        fun withServicesAsGraphs(query: Query): Query =
            OpAsQuery.asQuery(Transformer.transform(servicesAsGraphs, Algebra.compile(query)))
    }

    @Test
    fun `the example GraphQL responses are processed without errors`() {
        assertEquals(emptyList(), processingErrors)
    }

    @Test
    fun `generated KG matches example KG`() {
        val example = exampleDataset.defaultModel
        val generated = store.dataset.defaultModel
        // Compared as graphs, so that blank nodes match whatever their labels
        if (!generated.isIsomorphicWith(example)) {
            fun nTriples(model: Model) = ByteArrayOutputStream()
                .also { RDFDataMgr.write(it, model, Lang.NTRIPLES) }.toString(Charsets.UTF_8).lines().filter { it.isNotBlank() }.sorted()
            val onlyGenerated = nTriples(generated.difference(example))
            val onlyExample = nTriples(example.difference(generated))
            fail("The generated KG differs from the example KG.\n" +
                "Only in the generated KG (${onlyGenerated.size}):\n${onlyGenerated.joinToString("\n")}\n" +
                "Only in the example KG (${onlyExample.size}):\n${onlyExample.joinToString("\n")}")
        }
    }

    @TestFactory
    fun `competency questions pass on example KG`() = competencyQuestionTests("example KG", exampleDataset)

    @TestFactory
    fun `competency questions pass on generated KG`() = competencyQuestionTests("generated KG", store.dataset)

    /** A test of each competency question, comparing its results on [dataset] with the expected ones. */
    private fun competencyQuestionTests(kg: String, dataset: Dataset) = competencyQuestions
        .map { cq ->
            dynamicTest("${cq["#"]} on the $kg: ${cq["Competency Question"]}") {
                val query = QueryFactory.create(cq["SPARQL"]!!)
                val actual: ResultSetRewindable = QueryExecutionFactory.create(withServicesAsGraphs(query), dataset)
                    .use { ResultSetFactory.copyResults(it.execSelect()) }
                val expected = File(examplesDir, "expected/${cq["#"]}.tsv").inputStream()
                    .use { ResultSetFactory.copyResults(ResultSetMgr.read(it, ResultSetLang.SPARQLResultSetTSV)) }
                val matches = if (query.hasOrderBy()) ResultSetCompare.equalsByValueAndOrder(expected, actual)
                    else ResultSetCompare.equalsByValue(expected, actual)
                if (!matches) {
                    expected.reset()
                    actual.reset()
                    fail("expected:\n${ResultSetFormatter.asText(expected)}\nactual:\n${ResultSetFormatter.asText(actual)}")
                }
            }
        }
}
