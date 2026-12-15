package com.ibrahimdans.i18n.plugin.utils

import com.ibrahimdans.i18n.plugin.PlatformBaseTest
import com.intellij.json.psi.JsonFile
import com.intellij.json.psi.JsonObject
import com.intellij.openapi.command.WriteCommandAction
import org.jetbrains.yaml.psi.YAMLFile
import org.jetbrains.yaml.psi.YAMLMapping
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Deleting a key leaves the file as if the key had been removed by hand: no blank line, no empty object. */
class DeletePropertyAndSeparatorTest : PlatformBaseTest() {

    private var files = 0

    private fun json(text: String, vararg path: String): String {
        val file = myFixture.configureByText("en${files++}.json", text) as JsonFile
        WriteCommandAction.runWriteCommandAction(project) {
            var obj = file.topLevelValue as JsonObject
            path.dropLast(1).forEach { obj = obj.findProperty(it)!!.value as JsonObject }
            deletePropertyAndSeparator(obj.findProperty(path.last())!!)
        }
        return file.text
    }

    private fun yaml(text: String, vararg path: String): String {
        val file = myFixture.configureByText("en${files++}.yml", text) as YAMLFile
        WriteCommandAction.runWriteCommandAction(project) {
            var mapping = file.documents.first().topLevelValue as YAMLMapping
            path.dropLast(1).forEach { mapping = mapping.getKeyValueByKey(it)!!.value as YAMLMapping }
            deletePropertyAndSeparator(mapping.getKeyValueByKey(path.last())!!)
        }
        return file.text
    }

    @Test
    fun jsonLastKey() = assertEquals("{\n  \"a\": \"1\"\n}", json("{\n  \"a\": \"1\",\n  \"b\": \"2\"\n}", "b"))

    @Test
    fun jsonFirstKey() = assertEquals("{\n  \"b\": \"2\"\n}", json("{\n  \"a\": \"1\",\n  \"b\": \"2\"\n}", "a"))

    @Test
    fun jsonMiddleKey() = assertEquals(
        "{\n  \"a\": \"1\",\n  \"c\": \"3\"\n}",
        json("{\n  \"a\": \"1\",\n  \"b\": \"2\",\n  \"c\": \"3\"\n}", "b"),
    )

    @Test
    fun jsonObjectLeftEmptyGoesWithItsKey() = assertEquals(
        "{\n  \"a\": \"1\"\n}",
        json("{\n  \"a\": \"1\",\n  \"n\": {\n    \"x\": \"X\"\n  }\n}", "n", "x"),
    )

    @Test
    fun jsonObjectWithOtherKeysStays() = assertEquals(
        "{\n  \"n\": {\n    \"y\": \"Y\"\n  }\n}",
        json("{\n  \"n\": {\n    \"x\": \"X\",\n    \"y\": \"Y\"\n  }\n}", "n", "x"),
    )

    @Test
    fun yamlFirstNestedKey() = assertEquals("n:\n  y: Y\n", yaml("n:\n  x: X\n  y: Y\n", "n", "x"))

    @Test
    fun yamlLastNestedKey() = assertEquals("n:\n  x: X\n", yaml("n:\n  x: X\n  y: Y\n", "n", "y"))

    @Test
    fun yamlMappingLeftEmptyGoesWithItsKey() = assertEquals("a: 1\n", yaml("a: 1\nn:\n  x: X\n", "n", "x"))
}
