package com.tao.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tao.config.ProblemClassifyProperties;
import com.tao.service.impl.CustomModelProblemClassifier;
import com.tao.service.normalize.ProblemClassifyNormalizer;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Slf4j
class CustomModelProblemClassifierTest {

    private static final String KEY_PROBLEM = "\u95ee\u9898";
    private static final String KEY_TARGET_PROBLEM = "\u9488\u5bf9\u7684\u95ee\u9898";
    private static final String KEY_MAJOR_CODE = "\u95ee\u9898\u5927\u7c7b\u7f16\u53f7";
    private static final String KEY_MAJOR_NAME = "\u95ee\u9898\u5927\u7c7b\u540d\u79f0";
    private static final String KEY_MINOR_CODE = "\u95ee\u9898\u5c0f\u7c7b\u7f16\u53f7";
    private static final String KEY_MINOR_NAME = "\u95ee\u9898\u5c0f\u7c7b\u540d\u79f0";
    private static final String KEY_ANSWER = "\u5ba2\u670d\u56de\u7b54";
    private static final String KEY_RAW_SUMMARY = "\u539f\u6587\u6458\u8981";
    private static final String KEY_EXPLAIN = "\u89e3\u91ca";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldClassifyProblemsViaPythonService() throws Exception {
        ProblemClassifyProperties properties = buildProperties();
        String healthUrl = buildHealthUrl(properties.getCustom().getUrl());
        boolean available = isPythonServiceAvailable(healthUrl, properties);
        Assumptions.assumeTrue(
                available,
                () -> "Python classify service is unavailable, start it first: " + healthUrl
        );

        CustomModelProblemClassifier classifier = new CustomModelProblemClassifier(
                new ProblemClassifyNormalizer(objectMapper),
                properties,
                objectMapper
        );

        String info = """
                客户：喂。
                客服：哦，广东联通您的号码是18664925386的机主，对吧？
                客户：对啊。
                客服：来电就是问1下您，您现在这个合同套餐159块的，您下个月是保持正常用，还是给您改小到89块钱的自由套餐呢？
                客户：好。
                客户：就现在就按现在的情况这样子嘛，之前那合同那个到期了嘛，就按现在的嘛。
                客服：你现在259给您打完折是99，就说现在费用给您改少，改到89，89流量还比您之前更多啦，有120个G流量，打电话200分钟。如果后期你想改导，还随时可以改，早以后就没有合同限制。
                客户：还是1样的嘛。
                客户：我那要不我现在在上班，我有时间，我再了解1下，可以吗？
                客服：这也是感谢您13年的用户，就说直接就说费用直接给您改少了。
                客户：嗯，流量哎，流量多了是吧，费用改少了是吧？
                客服：对对，流量120个G流量，你之前的话是只有440个金。
                客户：好嫦娥全额通用的吗？
                客服：对，全国通用用不完，可以留下个月5G现在全网都是5G啦。
                客户：5G还是4G嘞。
                客户：嘘啊。
                客服：嗯，好嘞，先生，您您说。
                客户：改个89带不带付款的。
                客服：在付款都是共享啊，都1样的。
                客户：我我在我明白我我明白我的意思是是80手块，那带上付款不是99了。
                客服：就说你付款的话，你现在报你现在副卡代副卡的话都是1样的。
                客户：18周9还是99代破产？
                客服：您现849849。
                客户：啊，好吧。
                客服：对，那为您办理转套才留意用，好吧。
                客户：我真的在上班，我有时间我再了解嘛。
                客服：最多1分钟时间，欢迎您帮您转账才留意用，好吧。
                客户：好的。
                客户：好啊。
                客服：就说您看1下收到短信了吗？中国联通10016的短信收到您回复1个吧，那就多加格，就说帮你把之前那个159的合同套餐就给您关掉。您电话不关，您看1下，收到短信了吗？就耽误您1分钟最多1分钟时间，您看1下，收到短信了吗？
                客户：哼哼。
                客户：我没看呢。
                客服：哦，你现在看1下，把手机开免离。
                客服：减返回键。
                客服：嗯。
                客服：收到您回复1个吧就可以了。1般礼拜是9元，全家服务机套餐60G全国流量用不完，可以结转67省内流量，当月使用流量超时还15元气通话，1毛51分钟，优惠期年自动续约不涨价。现在下套餐啊，你好。
                客户：啊，可以可以。
                客户：喂喂。
                客户：喂喂。
                客服：啊，你好，可以听到吗？
                客户：听到了那短信有短信。
                客服：有短信，你点开在短信，最下面回复一个八就可以了。那你下个月就可以用。
                客户：嗯，那我我有时间，我有时间，我再搞吧。
                客服：下架套餐不可回转。
                客服：就耽误您1分钟时间，这也是感谢您13年的用户，就说您后续不行。如果你不喜欢，你，随时可以改这个没有合同的。
                客服：你改稿都可以改，39、49都可以改以后就没有合同。
                客户：好的。
                客户：嗯。
                客服：那您回复1个吧。
                客服：现在套餐不可回转可改，其他在售套餐原套餐经销、商管，其他短号都会取消，就不要再扣了。有副卡3元没有，不用管他，还可以享受每月多交流阳因素。有想包享受视频彩铃的小会员转移暂缓，不可解扣。同时发行1条宽带权益。如果需要包装宽带去拨打联通1010包装宽带后，不再赠送审内流量。先生，您在短信，对下面回复1个，把那个链接不需要点点不动。嗯，就像平常聊微信1样，你写1个八八过来就可以。
                客户：好的。
                客户：好的。
                客户：好的。
                客户：回来。
                客服：嗯，收到了哈，那就说你下个月就可以用，为您办理转套号了，您下个月留用就可以，好吧。
                客户：嗯。
                客服：好，那就不打扰您。您稍后根据语音播放V1对我的服务平衡满意。您要您来电，也请您给个10分。
                """;

        String problemExactJson = buildProblemsJson(
                problem("以事后了解为由推脱当下面对面办理", "客户:我那要不我现在在上班,我有时间,我再了解1下,可以吗?", "客户多次表示目前不方便听取推销,希望等后续有空再自行了解业务详情,这是典型的利用忙碌或拖延作为借口推脱办理"),
                problem("对套餐资费是否包含副卡扣费存在疑虑", "客户:我我在我明白我我明白我的意思是是80手块,那带上付款不是99了?", "客户对89元套餐的实际计费规则不清晰,重点确认该价格是否已包含副卡费用,担心叠加副卡后会产生额外的99元扣费")
        );

        String result = classifier.classify(info, problemExactJson);
        log.info("Python classify service result: {}", result);

        assertFalse(result == null || result.isBlank(), "Classification result must not be blank");

        JsonNode root = objectMapper.readTree(result);
        assertTrue(root.isArray(), "Classification result must be a JSON array");
        assertTrue(root.size() > 0, "Classification result should contain at least one item");

        JsonNode first = root.get(0);
        assertTrue(first.has(KEY_TARGET_PROBLEM), "Missing field: " + KEY_TARGET_PROBLEM);
        assertTrue(first.has(KEY_MAJOR_CODE), "Missing field: " + KEY_MAJOR_CODE);
        assertTrue(first.has(KEY_MAJOR_NAME), "Missing field: " + KEY_MAJOR_NAME);
        assertTrue(first.has(KEY_MINOR_CODE), "Missing field: " + KEY_MINOR_CODE);
        assertTrue(first.has(KEY_MINOR_NAME), "Missing field: " + KEY_MINOR_NAME);
        assertTrue(first.has(KEY_ANSWER), "Missing field: " + KEY_ANSWER);
        assertTrue(first.has(KEY_RAW_SUMMARY), "Missing field: " + KEY_RAW_SUMMARY);
        assertTrue(first.has(KEY_EXPLAIN), "Missing field: " + KEY_EXPLAIN);
    }

    @Test
    void shouldClassifyProblemsFromRealConversation() throws Exception {
        ProblemClassifyProperties properties = buildProperties();
        String healthUrl = buildHealthUrl(properties.getCustom().getUrl());
        boolean available = isPythonServiceAvailable(healthUrl, properties);
        Assumptions.assumeTrue(
                available,
                () -> "Python classify service is unavailable, start it first: " + healthUrl
        );

        CustomModelProblemClassifier classifier = new CustomModelProblemClassifier(
                new ProblemClassifyNormalizer(objectMapper),
                properties,
                objectMapper
        );

        String info = """
                客服：您好，中国联通给您来电，请问您的手机是13106726818的机主吗？
                客户：不是。
                客服：嗯，这个号码不是你吗？张，您不是姓张吗？
                客户：干嘛嘛？
                客服：嗯，我这边来电呢，是留意到您现在用这个套餐活动价没有了，下个月正常交到一个三十九块钱月租来电，想问下您是继续用，还是给您换个低点的呢？
                客户：什么意思啊？
                客服：嗯，你好，先生，就是您现在目前使用这个4G流量8原套餐吗？它是1个之前的1个老套餐，那我们这边从1号开放那个5G信号塔，您之前那个活动价就没有啦。然后的话下个月的话系统正常会收到您1个三十九块钱月租。所以这边的话就是问1下来电，我想问1下您是继续用，还是给您换个低1点呢？先生。
                客户：肯定低越低越好啊，8块钱呢。
                客服：嗯，目前的话您只要8块钱的是吧？目前的话就是最低的8块钱呢是要到五月份才更新出来，就是五G8块钱保号的这种五月份才要更新出来。您这边的话，需要的话，我可以帮您号码，先备注好，等五月份额分清楚来，您留意接下电话就行了。然后您换成那个保号，您看可以吗？那您您次月一号不是正常，要交到一个三十九吗？那您看这样可以吗？
                客户：对。
                客户：M欢迎。
                客户：嗯。
                客户：嗯。
                客户：嗯。
                客户：那你。
                客户：帮我改改最低的嘛。
                客服：嗯，那您您看这样可以吗？就是目前的话，5G最便宜的是一个二十四块钱，里面有10个就是流量和100分钟语音通话，这个是没有合约捆绑的，就是您暂时过渡使用一个月。然后然后您五月留意五月份留意接下我的电话啊，那这边的话嗯您先不要着急挂电话。为了保障保障您个人权益，我们您通10016给您下发条短信，您看到短信在短信上面回复一个八，然后这边系统的话就帮您备注好了。然后您五月份的话，留意接下我的电话。
                客户：不行吗？
                客服：您看可以吗？先生。
                客户：嗯。
                客户：好好。
                客服：先生，您这边收到短信了吗？
                客户：没收到啊。
                客服：您再看1下，您再看1下这边显示嗯，您的短信已经收到了哦，那您是不是？那您是不是设置了陌陌生那个呃短信拦截呢？啊，您看1下，就是您在那个下面回复1个八，然后您五月份的话，留意接下我的电话吗？先生。
                客户：因为没收到啊。
                客户：呃，收到了。
                客户：嗯嗯，好好好好。
                客服：那这边已经看到了，那这边最后耽误您几10秒钟给您读1个温馨提示啊，先生，那您好，24块钱，224块2毛创业，并进行套餐和6元。1是特惠包嗯次月生效设置彩铃服务，自动续订张业可以体验1次。10G通用流量7天内有效通化，打造1毛5分钟流量预售，五月美金不卡10元每G每个不用扣钱。那先套餐生效后不想用，可以随时转联通，在售套餐不能转，没有套餐。今年到期自动续约，稍后转接1个语音评价，麻烦你按个1给我1个好评。那这边的话，五月份您留意，接下电话就行了。那好，这边的话不打扰您了，祝您生活愉快啊，先生啊，好，再见啊。
                客户：嗯，好好好好好。
                客户：好好好。
                客户：嗯。
                """;

        String problemExactJson = buildProblemsJson(
                problem("质疑套餐资费调整的含义及涨价意图", "客户:什么意思啊？... 客户:肯定低越低越好啊，8块钱呢。", "客户一开始不理解客服所说的'活动价到期、下月涨至39元'的意思，认为当前的8元套餐很划算，对突然的涨价表示强烈不满和困惑，这是本段对话中最核心的异议点。"),
                problem("拒绝24元过渡方案，坚持等待5月的8元新套餐", "客户:不行吗？... 客户:帮我改改最低的嘛。", "当客服提出先办理24元的临时套餐作为过渡，等待5月正式推出8元套餐时，客户明确表示不接受24元这个'高价过渡'，说明其核心诉求是直接降档到8元，而非中间再加一个新套餐。")
        );

        String result = classifier.classify(info, problemExactJson);
        log.info("Real conversation classify result: {}", result);

        assertFalse(result == null || result.isBlank(), "Classification result must not be blank");

        JsonNode root = objectMapper.readTree(result);
        assertTrue(root.isArray(), "Classification result must be a JSON array");
        assertTrue(root.size() > 0, "Real conversation classification should contain at least one item");

        boolean hasUsableProblem = false;
        for (JsonNode item : root) {
            if (item.has(KEY_TARGET_PROBLEM) && !item.path(KEY_TARGET_PROBLEM).asText("").isBlank()) {
                hasUsableProblem = true;
                break;
            }
        }
        assertTrue(hasUsableProblem, "At least one classified item should contain a non-blank target problem");
    }

    private ObjectNode problem(String problem, String rawSummary, String explain) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put(KEY_PROBLEM, problem);
        node.put(KEY_RAW_SUMMARY, rawSummary);
        node.put(KEY_EXPLAIN, explain);
        return node;
    }

    private String buildProblemsJson(ObjectNode... problems) throws Exception {
        ArrayNode array = objectMapper.createArrayNode();
        for (ObjectNode problem : problems) {
            array.add(problem);
        }
        return objectMapper.writeValueAsString(array);
    }

    private ProblemClassifyProperties buildProperties() {
        ProblemClassifyProperties properties = new ProblemClassifyProperties();
        properties.setMode(ProblemClassifyProperties.Mode.CUSTOM);

        String url = firstNonBlank(
                System.getProperty("python.classify.url"),
                System.getenv("PYTHON_CLASSIFY_URL"),
                "http://127.0.0.1:9002/classify"
        );
        properties.getCustom().setUrl(url);
        properties.getCustom().setConnectTimeoutMs(Long.parseLong(firstNonBlank(
                System.getProperty("python.classify.connect-timeout-ms"),
                "2000"
        )));
        properties.getCustom().setReadTimeoutMs(Long.parseLong(firstNonBlank(
                System.getProperty("python.classify.read-timeout-ms"),
                "120000"
        )));
        return properties;
    }

    private boolean isPythonServiceAvailable(String healthUrl, ProblemClassifyProperties properties) {
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofMillis(properties.getCustom().getConnectTimeoutMs()))
                    .version(HttpClient.Version.HTTP_1_1)
                    .build();
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(healthUrl))
                    .version(HttpClient.Version.HTTP_1_1)
                    .timeout(Duration.ofMillis(properties.getCustom().getReadTimeoutMs()))
                    .GET()
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return response.statusCode() < 400 && response.body() != null && !response.body().isBlank();
        } catch (Exception e) {
            log.warn("Python classify service health check failed: {}", healthUrl, e);
            return false;
        }
    }

    private String buildHealthUrl(String classifyUrl) {
        if (classifyUrl.endsWith("/classify")) {
            return classifyUrl.substring(0, classifyUrl.length() - "/classify".length()) + "/health";
        }
        return classifyUrl;
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }
}
