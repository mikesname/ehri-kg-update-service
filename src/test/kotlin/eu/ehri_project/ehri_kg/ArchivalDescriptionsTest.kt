package eu.ehri_project.ehri_kg

import eu.ehri_project.ehri_kg.helpers.SourceHelper
import eu.ehri_project.ehri_kg.model.EHRIEvent
import eu.ehri_project.ehri_kg.model.EHRITypes
import eu.ehri_project.ehri_kg.processors.UpdatesProcessorFactory
import eu.ehri_project.ehri_kg.sparql.RemoteSparqlStore
import org.apache.jena.atlas.lib.DateTimeUtils
import org.apache.jena.query.Dataset
import org.apache.jena.query.DatasetFactory
import org.apache.jena.riot.Lang
import org.apache.jena.riot.RDFDataMgr
import org.apache.jena.riot.RDFParser
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.DisplayName
import kotlin.test.Test

class ArchivalDescriptionsTest : EntityTest() {

    override val updatesProcessor =
        UpdatesProcessorFactory(config, graphQLClient, RemoteSparqlStore(queryEndpoint, updateEndpoint))
            .createUpdateProcessor(EHRITypes.ARCHIVAL_DESCRIPTION)
    override val getTriplesSparqlPath = "src/test/resources/archivalDescriptions/getAllArchivalDescriptionsTriples.rq"
    override val getAllIdsSparqlPath = "src/test/resources/archivalDescriptions/getAllArchivalDescriptionsIds.rq"
    val kdCollectionData = RDFDataMgr.loadDataset("src/test/resources/archivalDescriptions/kdCollection.ttl")
    val wienerLibraryCollectionData = RDFDataMgr.loadDataset("src/test/resources/archivalDescriptions/wienerLibraryCollection.ttl")
    val wienerLibraryCollectionDataUpdated = RDFDataMgr.loadDataset("src/test/resources/archivalDescriptions/wienerLibraryCollectionUpdated.ttl")
    val niodCollectionData = RDFDataMgr.loadDataset("src/test/resources/archivalDescriptions/niodCollection.ttl")
    val wienerLibraryCollectionJsonGraphQLData = SourceHelper.readFile("src/test/resources/archivalDescriptions/wienerLibraryCollectionJsonGraphQL.json")

    override fun doCreateTestData() {
        updatesProcessor.create(kdCollectionData)
        updatesProcessor.create(wienerLibraryCollectionData)
    }

    override fun doCleanUp() {
        updatesProcessor.delete(EHRIEvent(
            "dummy",
            "delete-event",
            DateTimeUtils.nowAsString(),
            "be-002157-kd_00017",
            "DocumentaryUnit"
        ))
        updatesProcessor.delete(EHRIEvent(
            "dummy",
            "delete-event",
            DateTimeUtils.nowAsString(),
            "gb-003348-wl3000_9_1-1",
            "DocumentaryUnit"
        ))
        updatesProcessor.delete(EHRIEvent(
            "dummy",
            "delete-event",
            DateTimeUtils.nowAsString(),
            "nl-002896-mf1014417",
            "DocumentaryUnit"
        ))
        updatesProcessor.delete(EHRIEvent(
            "dummy",
            "delete-event",
            DateTimeUtils.nowAsString(),
            "gb-003348-wl3000_9_1",
            "DocumentaryUnit"
        ))
    }

    @Test
    @DisplayName("Deletion of one archival description is satisfactory")
    fun testDeletion() {
        updatesProcessor.delete(EHRIEvent(
            "dummy",
            "delete-event",
            DateTimeUtils.nowAsString(),
            "be-002157-kd_00017",
            "Country"
        ))

        Assertions.assertTrue { retrieveAllEntityIds().size == 1 }

        val kdCollectionPersistedData = retrieveEntityTriples("be-002157-kd_00017")
        val kdCollectionDataStatements = kdCollectionData.defaultModel.listStatements().toList()

        //These should have been deleted
        assertStatementsNotExist(kdCollectionDataStatements, kdCollectionPersistedData, listOf(
            "https://www.ica.org/standards/RiC/ontology#hasOrHadSubject",
            "https://www.ica.org/standards/RiC/ontology#thingIsTargetOfRelation",
            "https://www.ica.org/standards/RiC/ontology#thingIsSourceOfRelation",
            "https://www.ica.org/standards/RiC/ontology#hasCreator"
        ))

        //These should have been preserved
        assertStatementsExist(kdCollectionDataStatements, kdCollectionPersistedData, listOf(
            "https://www.ica.org/standards/RiC/ontology#hasOrHadSubject",
            "https://www.ica.org/standards/RiC/ontology#thingIsTargetOfRelation",
            "https://www.ica.org/standards/RiC/ontology#thingIsSourceOfRelation",
            "https://www.ica.org/standards/RiC/ontology#hasCreator"
        ))
    }

    @Test
    @DisplayName("Update of one archival description is satisfactory")
    fun testUpdate() {
        doTestUpdate(wienerLibraryCollectionDataUpdated)
    }

    @Test
    @DisplayName("Update of one archival description with JSON data is satisfactory")
    fun testUpdateWithGraphQLData() {
        val updatedData = updatesProcessor.transformToRDF(wienerLibraryCollectionJsonGraphQLData)
        doTestUpdate(updatedData)
    }

    private fun doTestUpdate(data: Dataset) {
        val statementsBeforeUpdate = retrieveEntityTriples("gb-003348-wl3000_9_1-1").toList()

        assertNotStartingWith(statementsBeforeUpdate, listOf(
            "https://www.ica.org/standards/RiC/ontology#scopeAndContent"
        ), "[Test update]")

        assertExistenceOfOnlyOne(statementsBeforeUpdate, "http://lod.ehri-project-test.eu/ontology#biographicalHistory")

        assertNonExistence(statementsBeforeUpdate, "https://www.ica.org/standards/RiC/ontology#accruals")

        updatesProcessor.update(EHRIEvent(
            "dummy",
            "update-event",
            DateTimeUtils.nowAsString(),
            "gb-003348-wl3000_9_1-1",
            "Repository"
        ), data)

        val persistedWienerLibraryUpdatedData = retrieveEntityTriples("gb-003348-wl3000_9_1-1")
        val wienerLibraryCollectionDataStatements = wienerLibraryCollectionData.defaultModel.listStatements().toList()
        val statementsAfterUpdate = retrieveEntityTriples("gb-003348-wl3000_9_1-1").toList()

        assertStartingWith(statementsAfterUpdate, listOf(
            "https://www.ica.org/standards/RiC/ontology#scopeAndContent"
        ), "[Test update]")

        assertStartingWith(statementsAfterUpdate, listOf(
            "https://www.ica.org/standards/RiC/ontology#accruals"
        ), "Test update")

        assertNonExistence(statementsAfterUpdate, "http://lod.ehri-project-test.eu/ontology#biographicalHistory")

        // The rest of the properties should be identical
        assertStatementsExcluding(wienerLibraryCollectionDataStatements, persistedWienerLibraryUpdatedData, listOf(
            "https://www.ica.org/standards/RiC/ontology#scopeAndContent",
            "https://www.ica.org/standards/RiC/ontology#accruals",
            "http://lod.ehri-project-test.eu/ontology#biographicalHistory"
        ))

        Assertions.assertTrue { retrieveAllEntityIds().size == 2 }
    }

    @Test
    @DisplayName("Creation of a new archival description is satisfactory")
    fun testCreation() {
        updatesProcessor.create(niodCollectionData)

        Assertions.assertTrue { retrieveAllEntityIds().size == 3 }

        val niodCollectionPersistedData = retrieveEntityTriples("nl-002896-mf1014417")
        val niodCollectionDataStatements = niodCollectionData.defaultModel.listStatements().toList()

        //Everything should be identical
        assertStatementsExist(niodCollectionDataStatements, niodCollectionPersistedData)

        Assertions.assertTrue { niodCollectionData.defaultModel.listStatements().toList().size == niodCollectionPersistedData.size }
    }

    @Test
    @DisplayName("Updating a unit keeps the links to its child units")
    fun testParentUpdateKeepsChildren() {
        val parent = "http://lod.ehri-project-test.eu/units/gb-003348-wl3000_9_1"
        val child = "http://lod.ehri-project-test.eu/units/gb-003348-wl3000_9_1-1"
        fun parentIncludesChild() = retrieveEntityTriples("gb-003348-wl3000_9_1-1").any {
            it.subject.uri == parent && it.predicate.uri == "https://www.ica.org/standards/RiC/ontology#includesOrIncluded" &&
                it.`object`.asResource().uri == child
        }

        // The child's mapping links its parent to it
        updatesProcessor.update(EHRIEvent(
            "dummy",
            "update-event",
            DateTimeUtils.nowAsString(),
            "gb-003348-wl3000_9_1-1",
            "DocumentaryUnit"
        ), updatesProcessor.transformToRDF(wienerLibraryCollectionJsonGraphQLData))
        Assertions.assertTrue { parentIncludesChild() }

        val parentData = DatasetFactory.create().also {
            RDFParser.fromString("""
                <$parent> a <http://lod.ehri-project-test.eu/ontology#RecordSet> ;
                    <https://www.ica.org/standards/RiC/ontology#title> "Parent" .
            """.trimIndent()).lang(Lang.TURTLE).parse(it)
        }
        updatesProcessor.update(EHRIEvent(
            "dummy",
            "update-event",
            DateTimeUtils.nowAsString(),
            "gb-003348-wl3000_9_1",
            "DocumentaryUnit"
        ), parentData)
        Assertions.assertTrue { parentIncludesChild() }
    }

}
