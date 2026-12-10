package io.github.joeyzhou.hermes.guard;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 轻量纯 Java HuggingFace tokenizer.json 解析器，避免引入原生分词动态库即可驱动 Shield-ONNX 推理。
 */
final class WordPieceJsonTokenizer {

    private final Map<String, Integer> vocab;
    private final int clsId;
    private final int sepId;
    private final int unkId;
    private final int padId;
    private final boolean lowercase;

    private WordPieceJsonTokenizer(
            Map<String, Integer> vocab,
            int clsId,
            int sepId,
            int unkId,
            int padId,
            boolean lowercase
    ) {
        this.vocab = vocab;
        this.clsId = clsId;
        this.sepId = sepId;
        this.unkId = unkId;
        this.padId = padId;
        this.lowercase = lowercase;
    }

    static WordPieceJsonTokenizer load(Path tokenizerPath, ObjectMapper objectMapper) throws IOException {
        JsonNode root = objectMapper.readTree(tokenizerPath.toFile());
        Map<String, Integer> vocab = new HashMap<>();
        JsonNode vocabNode = root.path("model").path("vocab");
        if (vocabNode.isObject()) {
            vocabNode.properties().forEach(entry -> vocab.put(entry.getKey(), entry.getValue().asInt()));
        } else if (vocabNode.isArray()) {
            for (int i = 0; i < vocabNode.size(); i++) {
                JsonNode item = vocabNode.get(i);
                String token = item.isArray() && !item.isEmpty() ? item.get(0).asString("") : item.asString("");
                if (!token.isEmpty()) {
                    vocab.put(token, i);
                }
            }
        }
        int clsId = resolveSpecial(vocab, List.of("[CLS]", "<s>"), 101);
        int sepId = resolveSpecial(vocab, List.of("[SEP]", "</s>"), 102);
        int unkId = resolveSpecial(vocab, List.of("[UNK]", "<unk>"), 100);
        int padId = resolveSpecial(vocab, List.of("[PAD]", "<pad>"), 0);
        boolean lowercase = root.path("normalizer").path("lowercase").asBoolean(true);
        return new WordPieceJsonTokenizer(vocab, clsId, sepId, unkId, padId, lowercase);
    }

    EncodedInput encode(String text, int maxSeqLength) {
        int limit = Math.max(8, maxSeqLength);
        List<Integer> ids = new ArrayList<>(Math.min(limit, 64));
        ids.add(clsId);

        String normalized = text == null ? "" : (lowercase ? text.toLowerCase(Locale.ROOT) : text);
        for (String token : basicSplit(normalized)) {
            if (ids.size() >= limit - 1) {
                break;
            }
            for (int subId : wordPiece(token)) {
                if (ids.size() >= limit - 1) {
                    break;
                }
                ids.add(subId);
            }
        }
        ids.add(sepId);

        int len = ids.size();
        long[] inputIds = new long[len];
        long[] attentionMask = new long[len];
        long[] tokenTypeIds = new long[len];
        for (int i = 0; i < len; i++) {
            inputIds[i] = ids.get(i);
            attentionMask[i] = 1L;
            tokenTypeIds[i] = 0L;
        }
        return new EncodedInput(inputIds, attentionMask, tokenTypeIds, padId);
    }

    private List<Integer> wordPiece(String word) {
        if (vocab.containsKey(word)) {
            return List.of(vocab.get(word));
        }
        if (vocab.containsKey("▁" + word)) {
            return List.of(vocab.get("▁" + word));
        }
        List<Integer> subIds = new ArrayList<>();
        int start = 0;
        while (start < word.length()) {
            int end = word.length();
            Integer matchedId = null;
            while (start < end) {
                String piece = word.substring(start, end);
                String candidate = start == 0 ? piece : "##" + piece;
                Integer id = vocab.get(candidate);
                if (id == null && start == 0) {
                    id = vocab.get("▁" + piece);
                }
                if (id != null) {
                    matchedId = id;
                    break;
                }
                end--;
            }
            if (matchedId == null) {
                return List.of(unkId);
            }
            subIds.add(matchedId);
            start = end;
        }
        return subIds.isEmpty() ? List.of(unkId) : subIds;
    }

    private static List<String> basicSplit(String text) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            int count = Character.charCount(cp);
            if (Character.isWhitespace(cp)) {
                flush(tokens, current);
            } else if (isCjk(cp) || isPunctuation(cp)) {
                flush(tokens, current);
                tokens.add(new String(Character.toChars(cp)));
            } else {
                current.appendCodePoint(cp);
            }
            i += count;
        }
        flush(tokens, current);
        return tokens;
    }

    private static void flush(List<String> tokens, StringBuilder current) {
        if (!current.isEmpty()) {
            tokens.add(current.toString());
            current.setLength(0);
        }
    }

    private static boolean isCjk(int cp) {
        return (cp >= 0x4E00 && cp <= 0x9FFF)
                || (cp >= 0x3400 && cp <= 0x4DBF)
                || (cp >= 0xF900 && cp <= 0xFAFF);
    }

    private static boolean isPunctuation(int cp) {
        int type = Character.getType(cp);
        return type >= Character.DASH_PUNCTUATION && type <= Character.OTHER_PUNCTUATION;
    }

    private static int resolveSpecial(Map<String, Integer> vocab, List<String> candidates, int fallback) {
        for (String c : candidates) {
            Integer id = vocab.get(c);
            if (id != null) {
                return id;
            }
        }
        return fallback;
    }

    record EncodedInput(long[] inputIds, long[] attentionMask, long[] tokenTypeIds, int padId) {
    }
}
