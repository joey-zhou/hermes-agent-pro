package io.github.joeyzhou.hermes.guard;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 纯 Java HuggingFace tokenizer.json 解析器，兼容 BPE（含 Metaspace / ByteLevel / 字节回退）、
 * Unigram 与 WordPiece 三类模型，零原生分词依赖即可驱动本地 ONNX 护栏推理。
 */
final class HuggingFaceJsonTokenizer {

    private static final Pattern BYTE_LEVEL_PATTERN = Pattern.compile(
            "'s|'t|'re|'ve|'m|'ll|'d| ?\\p{L}+| ?\\p{N}+| ?[^\\s\\p{L}\\p{N}]+|\\s+(?!\\S)|\\s+"
    );
    private static final char[] BYTE_TO_UNICODE = buildByteToUnicodeTable();

    enum ModelType {
        BPE,
        WORDPIECE,
        UNIGRAM
    }

    private final ModelType modelType;
    private final Map<String, Integer> vocab;
    private final Map<Long, Long> bpeMerges;
    private final double[] unigramScores;
    private final int maxUnigramPieceLen;
    private final int[] byteFallbackIds;
    private final boolean byteFallback;
    private final boolean fuseUnk;
    private final boolean ignoreMerges;
    private final String continuingSubwordPrefix;
    private final int[] prefixSpecialIds;
    private final int[] suffixSpecialIds;
    private final int unkId;
    private final int padId;
    private final List<SpecialTokenEntry> specialTokens;
    private final List<NormalizerStep> normalizerSteps;
    private final PreTokenizerConfig preTokenizer;

    private HuggingFaceJsonTokenizer(
            ModelType modelType,
            Map<String, Integer> vocab,
            Map<Long, Long> bpeMerges,
            double[] unigramScores,
            int maxUnigramPieceLen,
            int[] byteFallbackIds,
            boolean byteFallback,
            boolean fuseUnk,
            boolean ignoreMerges,
            String continuingSubwordPrefix,
            int[] prefixSpecialIds,
            int[] suffixSpecialIds,
            int unkId,
            int padId,
            List<SpecialTokenEntry> specialTokens,
            List<NormalizerStep> normalizerSteps,
            PreTokenizerConfig preTokenizer
    ) {
        this.modelType = modelType;
        this.vocab = vocab;
        this.bpeMerges = bpeMerges;
        this.unigramScores = unigramScores;
        this.maxUnigramPieceLen = maxUnigramPieceLen;
        this.byteFallbackIds = byteFallbackIds;
        this.byteFallback = byteFallback;
        this.fuseUnk = fuseUnk;
        this.ignoreMerges = ignoreMerges;
        this.continuingSubwordPrefix = continuingSubwordPrefix;
        this.prefixSpecialIds = prefixSpecialIds;
        this.suffixSpecialIds = suffixSpecialIds;
        this.unkId = unkId;
        this.padId = padId;
        this.specialTokens = specialTokens;
        this.normalizerSteps = normalizerSteps;
        this.preTokenizer = preTokenizer;
    }

    static HuggingFaceJsonTokenizer load(Path tokenizerPath, ObjectMapper objectMapper) throws IOException {
        JsonNode root = objectMapper.readTree(tokenizerPath.toFile());
        JsonNode modelNode = root.path("model");
        JsonNode vocabNode = modelNode.path("vocab");

        Map<String, Integer> vocab = new HashMap<>(vocabNode.size() > 0 ? (int) (vocabNode.size() / 0.75f) + 64 : 256);
        double[] unigramScores = null;
        int maxUnigramPieceLen = 1;

        if (vocabNode.isObject()) {
            vocabNode.properties().forEach(entry -> vocab.put(entry.getKey(), entry.getValue().asInt()));
        } else if (vocabNode.isArray()) {
            unigramScores = new double[vocabNode.size()];
            for (int i = 0; i < vocabNode.size(); i++) {
                JsonNode item = vocabNode.get(i);
                String token;
                double score = -10.0;
                if (item.isArray() && !item.isEmpty()) {
                    token = item.get(0).asString("");
                    if (item.size() > 1) {
                        score = item.get(1).asDouble(-10.0);
                    }
                } else {
                    token = item.asString("");
                }
                if (!token.isEmpty()) {
                    vocab.put(token, i);
                    unigramScores[i] = score;
                    if (token.length() > maxUnigramPieceLen) {
                        maxUnigramPieceLen = token.length();
                    }
                }
            }
        }

        // 注册 added_tokens 并按长度降序保留特殊词元，确保原文中的显式特殊标记不被切碎。
        List<SpecialTokenEntry> specialTokens = new ArrayList<>();
        JsonNode addedTokensNode = root.path("added_tokens");
        if (addedTokensNode.isArray()) {
            for (JsonNode entry : addedTokensNode) {
                String content = entry.path("content").asString("");
                int id = entry.path("id").asInt(-1);
                if (!content.isEmpty() && id >= 0) {
                    vocab.putIfAbsent(content, id);
                    if (entry.path("special").asBoolean(false)) {
                        specialTokens.add(new SpecialTokenEntry(content, id));
                    }
                }
            }
        }
        specialTokens.sort(Comparator.comparingInt((SpecialTokenEntry e) -> e.content().length()).reversed());

        ModelType modelType = detectModelType(modelNode, vocabNode);

        // 将 BPE merges 压缩为 (leftId, rightId) -> (rank, mergedId) 长整型映射，避免热路径字符串分配。
        Map<Long, Long> bpeMerges = Map.of();
        JsonNode mergesNode = modelNode.path("merges");
        if (modelType == ModelType.BPE && mergesNode.isArray() && !mergesNode.isEmpty()) {
            bpeMerges = new HashMap<>((int) (mergesNode.size() / 0.75f) + 64);
            for (int rank = 0; rank < mergesNode.size(); rank++) {
                JsonNode item = mergesNode.get(rank);
                String left;
                String right;
                if (item.isArray() && item.size() >= 2) {
                    left = item.get(0).asString("");
                    right = item.get(1).asString("");
                } else {
                    String pair = item.asString("");
                    int sep = pair.indexOf(' ');
                    if (sep <= 0 || sep >= pair.length() - 1) {
                        continue;
                    }
                    left = pair.substring(0, sep);
                    right = pair.substring(sep + 1);
                }
                Integer leftId = vocab.get(left);
                Integer rightId = vocab.get(right);
                Integer mergedId = vocab.get(left + right);
                if (leftId != null && rightId != null && mergedId != null) {
                    bpeMerges.putIfAbsent(packPair(leftId, rightId), packPair(rank, mergedId));
                }
            }
        }

        boolean byteFallback = modelNode.path("byte_fallback").asBoolean(false);
        int[] byteFallbackIds = new int[256];
        Arrays.fill(byteFallbackIds, -1);
        if (byteFallback) {
            for (int b = 0; b < 256; b++) {
                String hex = String.format(Locale.ROOT, "<0x%02X>", b);
                Integer id = vocab.get(hex);
                if (id != null) {
                    byteFallbackIds[b] = id;
                }
            }
        }

        boolean fuseUnk = modelNode.path("fuse_unk").asBoolean(false);
        boolean ignoreMerges = modelNode.path("ignore_merges").asBoolean(false);
        String continuingPrefix = modelNode.path("continuing_subword_prefix").isString()
                ? modelNode.path("continuing_subword_prefix").asString("##")
                : "##";

        int unkId = resolveUnkId(modelNode, vocab);
        int padId = resolvePadId(root.path("padding"), vocab);
        PostProcessorSpecials specials = resolvePostProcessor(root.path("post_processor"), vocab);
        List<NormalizerStep> normalizerSteps = parseNormalizer(root.path("normalizer"));
        PreTokenizerConfig preTokenizer = parsePreTokenizer(root.path("pre_tokenizer"), modelType);

        return new HuggingFaceJsonTokenizer(
                modelType, vocab, bpeMerges, unigramScores, maxUnigramPieceLen,
                byteFallbackIds, byteFallback, fuseUnk, ignoreMerges, continuingPrefix,
                specials.prefixIds(), specials.suffixIds(), unkId, padId,
                specialTokens, normalizerSteps, preTokenizer
        );
    }

    ModelType modelType() {
        return modelType;
    }

    int[] prefixSpecialIds() {
        return prefixSpecialIds.clone();
    }

    int[] suffixSpecialIds() {
        return suffixSpecialIds.clone();
    }

    EncodedInput encode(String text, int maxSeqLength) {
        int limit = Math.max(8, maxSeqLength);
        int contentLimit = Math.max(1, limit - prefixSpecialIds.length - suffixSpecialIds.length);

        List<Integer> ids = new ArrayList<>(Math.min(limit, 128));
        for (int id : prefixSpecialIds) {
            ids.add(id);
        }

        String raw = text == null ? "" : text;
        List<TextSegment> segments = splitSpecialTokens(raw);
        boolean isFirstPiece = true;

        outer:
        for (TextSegment seg : segments) {
            if (seg.specialId() >= 0) {
                if (ids.size() - prefixSpecialIds.length >= contentLimit) {
                    break;
                }
                ids.add(seg.specialId());
                isFirstPiece = false;
                continue;
            }
            String normalized = applyNormalizer(seg.text());
            if (normalized.isEmpty()) {
                continue;
            }
            List<String> pieces = preTokenize(normalized, isFirstPiece);
            if (!pieces.isEmpty()) {
                isFirstPiece = false;
            }
            for (String piece : pieces) {
                if (ids.size() - prefixSpecialIds.length >= contentLimit) {
                    break outer;
                }
                encodePieceInto(piece, ids, prefixSpecialIds.length + contentLimit);
            }
        }

        for (int id : suffixSpecialIds) {
            ids.add(id);
        }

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

    private void encodePieceInto(String piece, List<Integer> out, int maxTotalSize) {
        switch (modelType) {
            case BPE -> encodeBpePiece(piece, out, maxTotalSize);
            case UNIGRAM -> encodeUnigramPiece(piece, out, maxTotalSize);
            case WORDPIECE -> encodeWordPiece(piece, out, maxTotalSize);
        }
    }

    private void encodeBpePiece(String piece, List<Integer> out, int maxTotalSize) {
        if (piece.isEmpty()) {
            return;
        }
        if (ignoreMerges) {
            Integer direct = vocab.get(piece);
            if (direct != null) {
                if (out.size() < maxTotalSize) {
                    out.add(direct);
                }
                return;
            }
        }

        // 将每个 Unicode 码点映射为初始词元 ID，未登录字符在启用 byte_fallback 时回退到 UTF-8 字节词元。
        int[] buf = new int[piece.length() * 4];
        int len = 0;
        for (int i = 0; i < piece.length(); ) {
            int cp = piece.codePointAt(i);
            int charCount = Character.charCount(cp);
            String ch = piece.substring(i, i + charCount);
            Integer id = vocab.get(ch);
            if (id != null) {
                buf[len++] = id;
            } else if (byteFallback) {
                byte[] utf8 = ch.getBytes(StandardCharsets.UTF_8);
                for (byte b : utf8) {
                    int bId = byteFallbackIds[b & 0xFF];
                    buf[len++] = bId >= 0 ? bId : unkId;
                }
            } else if (!fuseUnk || len == 0 || buf[len - 1] != unkId) {
                buf[len++] = unkId;
            }
            i += charCount;
        }

        // 按 merges 优先级（rank 最小者优先）原地循环合并相邻词元对，与 HuggingFace tokenizers 保持一致。
        while (len >= 2) {
            int bestRank = Integer.MAX_VALUE;
            int bestLeft = -1;
            int bestRight = -1;
            int bestMerged = -1;
            for (int i = 0; i < len - 1; i++) {
                Long packed = bpeMerges.get(packPair(buf[i], buf[i + 1]));
                if (packed != null) {
                    int rank = unpackHigh(packed);
                    if (rank < bestRank) {
                        bestRank = rank;
                        bestLeft = buf[i];
                        bestRight = buf[i + 1];
                        bestMerged = unpackLow(packed);
                    }
                }
            }
            if (bestMerged < 0) {
                break;
            }
            int write = 0;
            int read = 0;
            while (read < len) {
                if (read < len - 1 && buf[read] == bestLeft && buf[read + 1] == bestRight) {
                    buf[write++] = bestMerged;
                    read += 2;
                } else {
                    buf[write++] = buf[read++];
                }
            }
            len = write;
        }

        for (int i = 0; i < len && out.size() < maxTotalSize; i++) {
            out.add(buf[i]);
        }
    }

    private void encodeUnigramPiece(String piece, List<Integer> out, int maxTotalSize) {
        int n = piece.length();
        if (n == 0) {
            return;
        }
        double[] bestScore = new double[n + 1];
        int[] prevPos = new int[n + 1];
        int[] chosenId = new int[n + 1];
        Arrays.fill(bestScore, Double.NEGATIVE_INFINITY);
        bestScore[0] = 0.0;

        for (int start = 0; start < n; start++) {
            if (bestScore[start] == Double.NEGATIVE_INFINITY) {
                continue;
            }
            int maxEnd = Math.min(n, start + maxUnigramPieceLen);
            boolean matched = false;
            for (int end = start + 1; end <= maxEnd; end++) {
                String sub = piece.substring(start, end);
                Integer id = vocab.get(sub);
                if (id != null && unigramScores != null && id < unigramScores.length) {
                    double candidate = bestScore[start] + unigramScores[id];
                    if (candidate > bestScore[end]) {
                        bestScore[end] = candidate;
                        prevPos[end] = start;
                        chosenId[end] = id;
                    }
                    matched = true;
                }
            }
            if (!matched) {
                int step = Character.charCount(piece.codePointAt(start));
                int end = start + step;
                double candidate = bestScore[start] - 20.0;
                if (candidate > bestScore[end]) {
                    bestScore[end] = candidate;
                    prevPos[end] = start;
                    chosenId[end] = unkId;
                }
            }
        }

        List<Integer> reversed = new ArrayList<>();
        int cur = n;
        while (cur > 0) {
            reversed.add(chosenId[cur]);
            cur = prevPos[cur];
        }
        for (int i = reversed.size() - 1; i >= 0 && out.size() < maxTotalSize; i--) {
            out.add(reversed.get(i));
        }
    }

    private void encodeWordPiece(String word, List<Integer> out, int maxTotalSize) {
        Integer exact = vocab.get(word);
        if (exact != null) {
            if (out.size() < maxTotalSize) {
                out.add(exact);
            }
            return;
        }
        List<Integer> subIds = new ArrayList<>();
        int start = 0;
        while (start < word.length()) {
            int end = word.length();
            Integer matchedId = null;
            while (start < end) {
                String piece = word.substring(start, end);
                String candidate = start == 0 ? piece : continuingSubwordPrefix + piece;
                Integer id = vocab.get(candidate);
                if (id != null) {
                    matchedId = id;
                    break;
                }
                end--;
            }
            if (matchedId == null) {
                subIds = List.of(unkId);
                break;
            }
            subIds.add(matchedId);
            start = end;
        }
        for (int id : subIds) {
            if (out.size() >= maxTotalSize) {
                break;
            }
            out.add(id);
        }
    }

    private List<TextSegment> splitSpecialTokens(String text) {
        if (text.isEmpty() || specialTokens.isEmpty()) {
            return List.of(new TextSegment(text, -1));
        }
        List<TextSegment> result = new ArrayList<>();
        int pos = 0;
        int len = text.length();
        while (pos < len) {
            int earliestIdx = -1;
            SpecialTokenEntry matched = null;
            for (SpecialTokenEntry entry : specialTokens) {
                int idx = text.indexOf(entry.content(), pos);
                if (idx >= 0 && (earliestIdx < 0 || idx < earliestIdx)) {
                    earliestIdx = idx;
                    matched = entry;
                }
            }
            if (matched == null) {
                result.add(new TextSegment(text.substring(pos), -1));
                break;
            }
            if (earliestIdx > pos) {
                result.add(new TextSegment(text.substring(pos, earliestIdx), -1));
            }
            result.add(new TextSegment(matched.content(), matched.id()));
            pos = earliestIdx + matched.content().length();
        }
        return result;
    }

    private String applyNormalizer(String text) {
        String current = text;
        for (NormalizerStep step : normalizerSteps) {
            current = step.apply(current);
        }
        return current;
    }

    private List<String> preTokenize(String text, boolean isFirstPiece) {
        return switch (preTokenizer.type()) {
            case METASPACE -> preTokenizeMetaspace(text, isFirstPiece);
            case BYTE_LEVEL -> preTokenizeByteLevel(text);
            case BERT -> basicSplit(text);
        };
    }

    private List<String> preTokenizeMetaspace(String text, boolean isFirstPiece) {
        String rep = preTokenizer.replacement();
        String s = text.replace(" ", rep);
        boolean shouldPrepend = switch (preTokenizer.prependScheme()) {
            case "always" -> true;
            case "first" -> isFirstPiece;
            default -> false;
        };
        if (shouldPrepend && !s.isEmpty() && !s.startsWith(rep)) {
            s = rep + s;
        }
        if (!preTokenizer.split()) {
            return s.isEmpty() ? List.of() : List.of(s);
        }
        // Metaspace 切分保留前置标记与后续词元粘连（MergedWithNext）。
        List<String> pieces = new ArrayList<>();
        int repLen = rep.length();
        int start = 0;
        int searchFrom = s.startsWith(rep) ? repLen : 0;
        while (searchFrom < s.length()) {
            int next = s.indexOf(rep, searchFrom);
            if (next < 0) {
                break;
            }
            if (next > start) {
                pieces.add(s.substring(start, next));
            }
            start = next;
            searchFrom = next + repLen;
        }
        if (start < s.length()) {
            pieces.add(s.substring(start));
        }
        return pieces;
    }

    private List<String> preTokenizeByteLevel(String text) {
        String source = preTokenizer.addPrefixSpace() && !text.startsWith(" ") ? " " + text : text;
        List<String> pieces = new ArrayList<>();
        Matcher matcher = BYTE_LEVEL_PATTERN.matcher(source);
        while (matcher.find()) {
            byte[] utf8 = matcher.group().getBytes(StandardCharsets.UTF_8);
            StringBuilder mapped = new StringBuilder(utf8.length);
            for (byte b : utf8) {
                mapped.append(BYTE_TO_UNICODE[b & 0xFF]);
            }
            pieces.add(mapped.toString());
        }
        return pieces;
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

    private static ModelType detectModelType(JsonNode modelNode, JsonNode vocabNode) {
        String rawType = modelNode.path("type").asString("");
        if ("BPE".equalsIgnoreCase(rawType)) {
            return ModelType.BPE;
        }
        if ("Unigram".equalsIgnoreCase(rawType)) {
            return ModelType.UNIGRAM;
        }
        if ("WordPiece".equalsIgnoreCase(rawType)) {
            return ModelType.WORDPIECE;
        }
        if (vocabNode.isArray()) {
            return ModelType.UNIGRAM;
        }
        if (modelNode.path("merges").isArray() && !modelNode.path("merges").isEmpty()) {
            return ModelType.BPE;
        }
        return ModelType.WORDPIECE;
    }

    private static int resolveUnkId(JsonNode modelNode, Map<String, Integer> vocab) {
        JsonNode unkIdNode = modelNode.path("unk_id");
        if (unkIdNode.isInt()) {
            return unkIdNode.asInt();
        }
        String unkToken = modelNode.path("unk_token").asString("");
        if (!unkToken.isEmpty() && vocab.containsKey(unkToken)) {
            return vocab.get(unkToken);
        }
        return resolveSpecial(vocab, List.of("[UNK]", "<unk>"), 100);
    }

    private static int resolvePadId(JsonNode paddingNode, Map<String, Integer> vocab) {
        if (paddingNode.isObject() && paddingNode.path("pad_id").isInt()) {
            return paddingNode.path("pad_id").asInt();
        }
        return resolveSpecial(vocab, List.of("[PAD]", "<pad>"), 0);
    }

    private static PostProcessorSpecials resolvePostProcessor(JsonNode pp, Map<String, Integer> vocab) {
        if (pp.isObject()) {
            String type = pp.path("type").asString("");
            if ("TemplateProcessing".equals(type) && pp.path("single").isArray()) {
                JsonNode specialsMap = pp.path("special_tokens");
                List<Integer> prefix = new ArrayList<>();
                List<Integer> suffix = new ArrayList<>();
                boolean seenSequence = false;
                for (JsonNode elem : pp.path("single")) {
                    if (elem.has("Sequence")) {
                        seenSequence = true;
                    } else if (elem.has("SpecialToken")) {
                        String key = elem.path("SpecialToken").path("id").asString("");
                        Integer resolved = resolveTemplateSpecialId(key, specialsMap, vocab);
                        if (resolved != null) {
                            if (!seenSequence) {
                                prefix.add(resolved);
                            } else {
                                suffix.add(resolved);
                            }
                        }
                    }
                }
                if (!prefix.isEmpty() || !suffix.isEmpty()) {
                    return new PostProcessorSpecials(toIntArray(prefix), toIntArray(suffix));
                }
            }
            if ("BertProcessing".equals(type) || "RobertaProcessing".equals(type)) {
                int cls = pp.path("cls").isArray() && pp.path("cls").size() >= 2
                        ? pp.path("cls").get(1).asInt(resolveSpecial(vocab, List.of("[CLS]", "<s>"), 101))
                        : resolveSpecial(vocab, List.of("[CLS]", "<s>"), 101);
                int sep = pp.path("sep").isArray() && pp.path("sep").size() >= 2
                        ? pp.path("sep").get(1).asInt(resolveSpecial(vocab, List.of("[SEP]", "</s>"), 102))
                        : resolveSpecial(vocab, List.of("[SEP]", "</s>"), 102);
                return new PostProcessorSpecials(new int[]{cls}, new int[]{sep});
            }
        }
        int clsId = resolveSpecial(vocab, List.of("[CLS]", "<bos>", "<s>"), 101);
        int sepId = resolveSpecial(vocab, List.of("[SEP]", "<eos>", "</s>"), 102);
        return new PostProcessorSpecials(new int[]{clsId}, new int[]{sepId});
    }

    private static Integer resolveTemplateSpecialId(String key, JsonNode specialsMap, Map<String, Integer> vocab) {
        JsonNode entry = specialsMap.path(key);
        if (entry.isObject() && entry.path("ids").isArray() && !entry.path("ids").isEmpty()) {
            return entry.path("ids").get(0).asInt();
        }
        return vocab.get(key);
    }

    private static List<NormalizerStep> parseNormalizer(JsonNode node) {
        List<NormalizerStep> steps = new ArrayList<>();
        collectNormalizerSteps(node, steps);
        return steps;
    }

    private static void collectNormalizerSteps(JsonNode node, List<NormalizerStep> steps) {
        if (!node.isObject()) {
            return;
        }
        String type = node.path("type").asString("");
        switch (type) {
            case "Sequence" -> {
                for (JsonNode child : node.path("normalizers")) {
                    collectNormalizerSteps(child, steps);
                }
            }
            case "Replace" -> {
                JsonNode pattern = node.path("pattern");
                String content = node.path("content").asString("");
                if (pattern.has("String")) {
                    String target = pattern.path("String").asString("");
                    if (!target.isEmpty()) {
                        steps.add(s -> s.replace(target, content));
                    }
                } else if (pattern.has("Regex")) {
                    Pattern regex = Pattern.compile(pattern.path("Regex").asString(""));
                    steps.add(s -> regex.matcher(s).replaceAll(content));
                }
            }
            case "Lowercase" -> steps.add(s -> s.toLowerCase(Locale.ROOT));
            case "BertNormalizer" -> {
                if (node.path("lowercase").asBoolean(true)) {
                    steps.add(s -> s.toLowerCase(Locale.ROOT));
                }
            }
            case "NFC" -> steps.add(s -> Normalizer.normalize(s, Normalizer.Form.NFC));
            case "NFKC" -> steps.add(s -> Normalizer.normalize(s, Normalizer.Form.NFKC));
            case "NFD" -> steps.add(s -> Normalizer.normalize(s, Normalizer.Form.NFD));
            case "NFKD" -> steps.add(s -> Normalizer.normalize(s, Normalizer.Form.NFKD));
            default -> {
                if (node.path("lowercase").asBoolean(false)) {
                    steps.add(s -> s.toLowerCase(Locale.ROOT));
                }
            }
        }
    }

    private static PreTokenizerConfig parsePreTokenizer(JsonNode node, ModelType modelType) {
        PreTokenizerConfig found = findPreTokenizer(node);
        if (found != null) {
            return found;
        }
        if (modelType == ModelType.UNIGRAM) {
            return new PreTokenizerConfig(PreTokenizerType.METASPACE, "▁", "always", true, false);
        }
        return new PreTokenizerConfig(PreTokenizerType.BERT, "▁", "never", true, false);
    }

    private static PreTokenizerConfig findPreTokenizer(JsonNode node) {
        if (!node.isObject()) {
            return null;
        }
        String type = node.path("type").asString("");
        if ("Metaspace".equals(type)) {
            String replacement = node.path("replacement").asString("▁");
            String prependScheme = node.has("prepend_scheme")
                    ? node.path("prepend_scheme").asString("always")
                    : (node.path("add_prefix_space").asBoolean(true) ? "always" : "never");
            boolean split = node.path("split").asBoolean(true);
            return new PreTokenizerConfig(PreTokenizerType.METASPACE, replacement, prependScheme, split, false);
        }
        if ("ByteLevel".equals(type)) {
            boolean addPrefixSpace = node.path("add_prefix_space").asBoolean(false);
            return new PreTokenizerConfig(PreTokenizerType.BYTE_LEVEL, " ", "never", true, addPrefixSpace);
        }
        if ("Sequence".equals(type) && node.path("pretokenizers").isArray()) {
            for (JsonNode child : node.path("pretokenizers")) {
                PreTokenizerConfig nested = findPreTokenizer(child);
                if (nested != null) {
                    return nested;
                }
            }
        }
        return null;
    }

    private static char[] buildByteToUnicodeTable() {
        boolean[] printable = new boolean[256];
        for (int b = '!'; b <= '~'; b++) {
            printable[b] = true;
        }
        for (int b = 0xA1; b <= 0xAC; b++) {
            printable[b] = true;
        }
        for (int b = 0xAE; b <= 0xFF; b++) {
            printable[b] = true;
        }
        char[] table = new char[256];
        int extra = 0;
        for (int b = 0; b < 256; b++) {
            if (printable[b]) {
                table[b] = (char) b;
            } else {
                table[b] = (char) (256 + extra++);
            }
        }
        return table;
    }

    private static long packPair(int high, int low) {
        return (((long) high) << 32) | (low & 0xFFFFFFFFL);
    }

    private static int unpackHigh(long packed) {
        return (int) (packed >>> 32);
    }

    private static int unpackLow(long packed) {
        return (int) packed;
    }

    private static int[] toIntArray(List<Integer> list) {
        int[] arr = new int[list.size()];
        for (int i = 0; i < list.size(); i++) {
            arr[i] = list.get(i);
        }
        return arr;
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

    @FunctionalInterface
    private interface NormalizerStep {
        String apply(String input);
    }

    private enum PreTokenizerType {
        METASPACE,
        BYTE_LEVEL,
        BERT
    }

    private record PreTokenizerConfig(
            PreTokenizerType type,
            String replacement,
            String prependScheme,
            boolean split,
            boolean addPrefixSpace
    ) {
    }

    private record SpecialTokenEntry(String content, int id) {
    }

    private record TextSegment(String text, int specialId) {
    }

    private record PostProcessorSpecials(int[] prefixIds, int[] suffixIds) {
    }

    record EncodedInput(long[] inputIds, long[] attentionMask, long[] tokenTypeIds, int padId) {
    }
}
