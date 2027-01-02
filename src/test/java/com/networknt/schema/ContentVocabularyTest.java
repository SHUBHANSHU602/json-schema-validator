/*
 * Copyright (c) 2023 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.networknt.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.networknt.schema.annotation.Annotation;
import com.networknt.schema.serialization.JsonMapperFactory;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.StringNode;

class ContentVocabularyTest {

    private static final ObjectMapper MAPPER = JsonMapperFactory.getInstance();
    private static final String CONTENT_SCHEMA = """
            {"contentEncoding":"base64","contentMediaType":"application/json",
             "contentSchema":{"type":"number"}}
            """;

    private static Stream<SpecificationVersion> modernDrafts() {
        return Stream.of(SpecificationVersion.DRAFT_2019_09, SpecificationVersion.DRAFT_2020_12);
    }

    private static Stream<Arguments> nonStringInstances() {
        return modernDrafts().flatMap(draft -> Stream.of("42", "1.5", "true", "false", "null", "[]", "{}")
                .map(instance -> Arguments.of(draft, instance)));
    }

    @ParameterizedTest
    @MethodSource("nonStringInstances")
    void contentAnnotationsDoNotApplyToNonStrings(SpecificationVersion draft, String instance) {
        Schema schema = SchemaRegistry.withDefaultDialect(draft).getSchema(CONTENT_SCHEMA);
        Result result = validate(schema, instance);
        assertTrue(result.getErrors().isEmpty());
        assertTrue(contentAnnotations(result).isEmpty());
    }

    @ParameterizedTest
    @EnumSource(value = SpecificationVersion.class, names = {"DRAFT_2019_09", "DRAFT_2020_12"})
    void contentKeywordsAreOnlyAnnotations(SpecificationVersion draft) {
        Schema schema = SchemaRegistry.withDefaultDialect(draft).getSchema(CONTENT_SCHEMA);
        // Neither invalid base64 nor decoded content that fails the content schema
        // may invalidate the enclosing string.
        for (String instance : List.of("\"not base64!\"", "\"e30=\"", "\"NDI=\"", "\"\"")) {
            Result result = validate(schema, instance);
            assertTrue(result.getErrors().isEmpty());
            assertEquals(MAPPER.readTree(CONTENT_SCHEMA), MAPPER.valueToTree(contentAnnotations(result)));
        }
    }

    @ParameterizedTest
    @MethodSource("modernDrafts")
    void byteArrayPropertyCollectsStringContentAnnotations(SpecificationVersion draft) {
        Schema schema = SchemaRegistry.withDefaultDialect(draft).getSchema("""
                {"properties":{"payload":{"type":"string","contentEncoding":"base64",
                  "contentMediaType":"application/json","contentSchema":{"type":"number"}}}}
                """);
        JsonNode instance = MAPPER.valueToTree(Map.of("payload", new byte[] { '4', '2' }));
        Result result = schema.validate(instance, OutputFormat.RESULT, ContentVocabularyTest::enableAnnotations);
        assertTrue(result.getErrors().isEmpty());
        assertEquals(MAPPER.readTree(CONTENT_SCHEMA), MAPPER.valueToTree(contentAnnotations(result)));
    }

    private static Stream<Arguments> withoutStringSiblingMediaType() {
        return modernDrafts().flatMap(draft -> Stream.of(
                "{\"contentSchema\":{\"type\":\"number\"}}",
                "{\"contentMediaType\":42,\"contentSchema\":true}",
                "{\"contentEncoding\":\"base64\",\"contentSchema\":{\"type\":\"number\"}}",
                "{\"allOf\":[{\"contentMediaType\":\"application/json\"},{\"contentSchema\":{\"type\":\"number\"}}]}",
                "{\"contentMediaType\":\"application/json\",\"allOf\":[{\"contentSchema\":{\"type\":\"number\"}}]}")
                .map(schema -> Arguments.of(draft, schema)));
    }

    @ParameterizedTest
    @MethodSource("withoutStringSiblingMediaType")
    void contentSchemaRequiresMediaTypeInSameSchemaObject(SpecificationVersion draft, String data) {
        Schema schema = SchemaRegistry.withDefaultDialect(draft).getSchema(data);
        Result result = validate(schema, "\"42\"");
        assertTrue(result.getErrors().isEmpty());
        assertFalse(contentAnnotations(result).containsKey("contentSchema"));
    }

    private static Stream<Arguments> booleanSchemas() {
        return modernDrafts().flatMap(draft -> Stream.of(true, false)
                .map(value -> Arguments.of(draft, value)));
    }

    @ParameterizedTest
    @MethodSource("booleanSchemas")
    void booleanContentSchemasArePreserved(SpecificationVersion draft, boolean value) {
        Schema schema = SchemaRegistry.withDefaultDialect(draft).getSchema(
                "{\"contentMediaType\":\"application/json\",\"contentSchema\":" + value + "}");
        Result result = validate(schema, "\"42\"");
        assertTrue(result.getErrors().isEmpty());
        assertEquals(MAPPER.readTree(Boolean.toString(value)),
                MAPPER.valueToTree(contentAnnotations(result).get("contentSchema")));

        JsonNode output = MAPPER.valueToTree(schema.validate("\"42\"", InputFormat.JSON, OutputFormat.LIST,
                ContentVocabularyTest::enableAnnotations));
        assertEquals(MAPPER.readTree(Boolean.toString(value)),
                output.path("details").get(0).path("annotations").path("contentSchema"));
    }

    @ParameterizedTest
    @EnumSource(value = SpecificationVersion.class, names = {"DRAFT_2019_09", "DRAFT_2020_12"})
    void annotationFilterDoesNotRequireCollectingMediaType(SpecificationVersion draft) {
        Schema schema = SchemaRegistry.withDefaultDialect(draft).getSchema(CONTENT_SCHEMA);
        Result result = schema.validate(MAPPER.readTree("\"42\""), OutputFormat.RESULT,
                context -> context.executionConfig(config -> config.annotationCollectionEnabled(true)
                        .annotationCollectionFilter("contentSchema"::equals)));
        assertTrue(result.getErrors().isEmpty());
        assertEquals(Map.of("contentSchema", MAPPER.readTree("{\"type\":\"number\"}")),
                contentAnnotations(result));
    }

    @ParameterizedTest
    @EnumSource(value = SpecificationVersion.class, names = {"DRAFT_2019_09", "DRAFT_2020_12"})
    void mixedInstanceLocationsDuringValidatingWalk(SpecificationVersion draft) {
        Schema schema = SchemaRegistry.withDefaultDialect(draft).getSchema(
                "{\"items\":" + CONTENT_SCHEMA + "}");
        Result result = schema.walk(MAPPER.readTree("[\"42\",42,\"not base64!\",null]"), true,
                ContentVocabularyTest::enableAnnotations);
        assertTrue(result.getErrors().isEmpty());
        List<String> locations = result.getExecutionContext().getAnnotations().asMap().values().stream()
                .flatMap(List::stream).filter(a -> a.getKeyword().startsWith("content"))
                .map(a -> a.getInstanceLocation().toString()).sorted().toList();
        assertEquals(List.of("/0", "/0", "/0", "/2", "/2", "/2"), locations);
    }

    @ParameterizedTest
    @EnumSource(value = SpecificationVersion.class, names = {"DRAFT_2019_09", "DRAFT_2020_12"})
    void disabledAnnotationCollectionDoesNotValidateContent(SpecificationVersion draft) {
        Schema schema = SchemaRegistry.withDefaultDialect(draft).getSchema(CONTENT_SCHEMA);
        Result result = schema.validate(MAPPER.readTree("\"not base64!\""), OutputFormat.RESULT,
                context -> context.executionConfig(config -> config.annotationCollectionEnabled(false)));
        assertTrue(result.getErrors().isEmpty());
        assertTrue(contentAnnotations(result).isEmpty());
    }

    @Test
    void draft7ContentValidationIsUnchanged() {
        Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7).getSchema(
                "{\"contentEncoding\":\"base64\",\"contentMediaType\":\"application/json\"}");
        assertFalse(validate(schema, "\"not base64!\"").getErrors().isEmpty());
        assertFalse(validate(schema, "\"bm90IGpzb24=\"").getErrors().isEmpty());
        assertTrue(validate(schema, "\"NDI=\"").getErrors().isEmpty());
        assertTrue(contentAnnotations(validate(schema, "42")).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "Application/JSON", "application/JSON", "APPLICATION/JSON",
            "Application/JSON; charset=UTF-8", "application/json; charset=\"UTF-8\"",
            "APPLICATION/JSON ; Charset=UTF-8; example=\"a;b\""})
    void draft7JsonMediaTypeIsCaseInsensitive(String mediaType) {
        Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7).getSchema(
                MAPPER.createObjectNode().put("contentMediaType", mediaType));
        assertTrue(schema.validate(StringNode.valueOf("{}")).isEmpty());
        assertFalse(schema.validate(StringNode.valueOf("not-json")).isEmpty());
        assertFalse(schema.validate(StringNode.valueOf(" ")).isEmpty());

        Schema encoded = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7).getSchema(
                MAPPER.createObjectNode().put("contentMediaType", mediaType).put("contentEncoding", "base64"));
        assertTrue(encoded.validate(StringNode.valueOf("e30=")).isEmpty());
        assertFalse(encoded.validate(StringNode.valueOf("bm90LWpzb24=")).isEmpty());
        assertEquals(List.of("contentEncoding"), encoded.validate(StringNode.valueOf("not base64!"))
                .stream().map(Error::getKeyword).toList());
    }

    @ParameterizedTest
    @ValueSource(strings = {"Application/JSON; charset=UTF-8", "application/json; charset=\"UTF-8\"",
            "APPLICATION/JSON ; Charset=UTF-8; example=\"a;b\""})
    void draft7JsonMediaTypeWithParametersRejectsMalformedUtf8(String mediaType) {
        Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7).getSchema(
                MAPPER.createObjectNode().put("contentMediaType", mediaType).put("contentEncoding", "base64"));
        assertTrue(schema.validate(StringNode.valueOf("e30=")).isEmpty());
        assertEquals(List.of("contentMediaType"), schema.validate(StringNode.valueOf("Iv8i"))
                .stream().map(Error::getKeyword).toList());
    }

    private static Stream<Arguments> jsonMediaTypesAndEncodings() {
        return Stream.of("application/json", "application/json; charset=utf-8", "Application/JSON; Charset=UTF-8")
                .flatMap(mediaType -> Stream.of(
                        Arguments.of(mediaType, "base64url", "e30"),
                        Arguments.of(mediaType, "BASE64URL", "e30"),
                        Arguments.of(mediaType, "base32", "PN6Q===="),
                        Arguments.of(mediaType, "base16", "7B7D"),
                        Arguments.of(mediaType, "gzip", "not-json"),
                        Arguments.of(mediaType, "ba\u017Fe64", "not-json")));
    }

    @ParameterizedTest
    @MethodSource("jsonMediaTypesAndEncodings")
    void draft7DoesNotParseUndecodedContentAsJson(String mediaType, String encoding, String instance) {
        Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7).getSchema(
                MAPPER.createObjectNode().put("contentMediaType", mediaType).put("contentEncoding", encoding));
        assertTrue(schema.validate(StringNode.valueOf(instance)).isEmpty());
        // Unknown encodings are not asserted and the media validator has not decoded them.
        assertTrue(schema.validate(StringNode.valueOf("not-json!")).isEmpty());
    }

    private static Stream<Arguments> base64MediaTypesAndEncodings() {
        return Stream.of("application/json", "Application/JSON; charset=UTF-8")
                .flatMap(mediaType -> Stream.of("base64", "Base64", "BASE64", "bAsE64")
                        .map(encoding -> Arguments.of(mediaType, encoding)));
    }

    @ParameterizedTest
    @MethodSource("base64MediaTypesAndEncodings")
    void draft7ValidatesBase64CaseInsensitively(String mediaType, String encoding) {
        SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7);
        Schema schema = registry.getSchema(
                MAPPER.createObjectNode().put("contentMediaType", mediaType).put("contentEncoding", encoding));
        assertTrue(schema.validate(StringNode.valueOf("e30=")).isEmpty());
        assertEquals(List.of("contentMediaType"), schema.validate(StringNode.valueOf("bm90LWpzb24="))
                .stream().map(Error::getKeyword).toList());
        assertEquals(List.of("contentMediaType"), schema.validate(StringNode.valueOf("Iv8i"))
                .stream().map(Error::getKeyword).toList());
        assertEquals(List.of("contentEncoding"), schema.validate(StringNode.valueOf("not base64!"))
                .stream().map(Error::getKeyword).toList());
        Schema encodingOnly = registry.getSchema(MAPPER.createObjectNode().put("contentEncoding", encoding));
        assertEquals(List.of("contentEncoding"), encodingOnly.validate(StringNode.valueOf("not base64!"))
                .stream().map(Error::getKeyword).toList());
    }

    private static Stream<Arguments> identityMediaTypesAndEncodings() {
        return Stream.of("application/json", "application/json; charset=utf-8")
                .flatMap(mediaType -> Stream.of("7bit", "7BIT", "8bit", "8BIT", "binary", "BINARY")
                        .map(encoding -> Arguments.of(mediaType, encoding)));
    }

    @ParameterizedTest
    @MethodSource("identityMediaTypesAndEncodings")
    void draft7ParsesIdentityEncodedJson(String mediaType, String encoding) {
        Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7).getSchema(
                MAPPER.createObjectNode().put("contentMediaType", mediaType).put("contentEncoding", encoding));
        assertTrue(schema.validate(StringNode.valueOf("{}")).isEmpty());
        assertEquals(List.of("contentMediaType"), schema.validate(StringNode.valueOf("not-json"))
                .stream().map(Error::getKeyword).toList());
    }

    @Test
    void draft7StillRejectsInvalidMediaTypeWithUnknownEncoding() {
        Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7).getSchema(
                MAPPER.createObjectNode().put("contentMediaType", "application/json; charset")
                        .put("contentEncoding", "base64url"));
        assertEquals(List.of("contentMediaType"), schema.validate(StringNode.valueOf("e30"))
                .stream().map(Error::getKeyword).toList());
    }

    @ParameterizedTest
    @MethodSource("modernDrafts")
    void mixedCaseContentEncodingRemainsAnnotationOnly(SpecificationVersion draft) {
        String mediaType = "Application/JSON; charset=UTF-8";
        Schema schema = SchemaRegistry.withDefaultDialect(draft).getSchema(
                MAPPER.createObjectNode().put("contentMediaType", mediaType).put("contentEncoding", "Base64"));
        Result result = validate(schema, "\"not base64!\"");
        assertTrue(result.getErrors().isEmpty());
        assertEquals(Map.of("contentMediaType", mediaType, "contentEncoding", "Base64"), contentAnnotations(result));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Text/plain", "APPLICATION/JWT", "X-Custom/data", "TEXT/plain; Charset=UTF-8"})
    void draft7AcceptsCaseInsensitiveNonJsonMediaTypes(String mediaType) {
        Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7).getSchema(
                MAPPER.createObjectNode().put("contentMediaType", mediaType));
        assertTrue(schema.validate(StringNode.valueOf("not-json")).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"appl\u0131cation/json", "appl\u0130cation/json", "application/", "TEXT/plain; broken",
            "Application/JSON; charset", "application/json; charset="})
    void draft7RejectsInvalidMediaTypes(String mediaType) {
        Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7).getSchema(
                MAPPER.createObjectNode().put("contentMediaType", mediaType));
        assertFalse(schema.validate(StringNode.valueOf("{}")).isEmpty());
    }

    private static Stream<byte[]> invalidUtf8Json() {
        return Stream.of(
                new byte[] {'"', (byte) 0xff, '"'},
                new byte[] {'"', (byte) 0xc0, (byte) 0xaf, '"'},
                new byte[] {'"', (byte) 0xe2, (byte) 0x82, '"'},
                new byte[] {'"', (byte) 0xed, (byte) 0xa0, (byte) 0x80, '"'},
                new byte[] {'"', (byte) 0xf4, (byte) 0x90, (byte) 0x80, (byte) 0x80, '"'});
    }

    @ParameterizedTest
    @MethodSource("invalidUtf8Json")
    void draft7RejectsBase64EncodedMalformedUtf8Json(byte[] bytes) {
        Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7).getSchema(
                "{\"contentEncoding\":\"base64\",\"contentMediaType\":\"application/json\"}");
        String instance = Base64.getEncoder().encodeToString(bytes);
        assertEquals(List.of("contentMediaType"), schema.validate(StringNode.valueOf(instance))
                .stream().map(Error::getKeyword).toList());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "null", "42", "\"\uFFFD\"", "\"\u00E9\uD83D\uDE00\""})
    void draft7AcceptsBase64EncodedValidUtf8Json(String json) {
        Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7).getSchema(
                "{\"contentEncoding\":\"base64\",\"contentMediaType\":\"application/json\"}");
        String instance = Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
        assertTrue(schema.validate(StringNode.valueOf(instance)).isEmpty());
    }

    @ParameterizedTest
    @MethodSource("modernDrafts")
    void malformedUtf8ContentRemainsAnnotationOnly(SpecificationVersion draft) {
        Schema schema = SchemaRegistry.withDefaultDialect(draft).getSchema(
                "{\"contentEncoding\":\"base64\",\"contentMediaType\":\"Application/JSON\"}");
        Result result = validate(schema, "\"Iv8i\"");
        assertTrue(result.getErrors().isEmpty());
        assertEquals(Map.of("contentEncoding", "base64", "contentMediaType", "Application/JSON"),
                contentAnnotations(result));
    }

    private static Result validate(Schema schema, String instance) {
        return schema.validate(MAPPER.readTree(instance), OutputFormat.RESULT, ContentVocabularyTest::enableAnnotations);
    }

    private static void enableAnnotations(ExecutionContext context) {
        context.executionConfig(config -> config.annotationCollectionEnabled(true).annotationCollectionFilter(k -> true));
    }

    private static Map<String, Object> contentAnnotations(Result result) {
        Map<String, Object> annotations = new LinkedHashMap<>();
        for (List<Annotation> entries : result.getExecutionContext().getAnnotations().asMap().values()) {
            for (Annotation annotation : entries) {
                if (annotation.isValid() && annotation.getKeyword().startsWith("content")) {
                    assertFalse(annotations.containsKey(annotation.getKeyword()));
                    annotations.put(annotation.getKeyword(), annotation.getValue());
                }
            }
        }
        return annotations;
    }
}
