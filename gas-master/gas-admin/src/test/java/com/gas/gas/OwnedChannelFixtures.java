package com.gas.gas;

import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import com.alibaba.fastjson2.JSONObject;
import com.gas.gas.service.IWxApiService;
import com.gas.gas.sms.ISmsSender;
import com.gas.gas.sms.SmsSendResult;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** External boundaries for isolated HTTP/database integration tests. */
@TestConfiguration
public class OwnedChannelFixtures {
    @Bean @Primary IWxApiService ownedWechat() {
        var wx = mock(IWxApiService.class);
        when(wx.buildAuthorizeUrl(anyString(), anyString())).thenAnswer(i ->
                "https://provider.invalid/authorize?state=" + i.getArgument(1));
        when(wx.getOpenidByCode(anyString())).thenAnswer(i -> "owned-" + i.getArgument(0));
        return wx;
    }
    @Bean @Primary Inbox ownedSmsInbox() { return new Inbox(); }
    public static class Inbox implements ISmsSender {
        private final ConcurrentHashMap<String,String> deliveries = new ConcurrentHashMap<>();
        public SmsSendResult sendDetailed(String phone, String template, String params, String business) {
            deliveries.put(phone, JSONObject.parseObject(params).getString("code"));
            return new SmsSendResult(SmsSendResult.Outcome.ACCEPTED, template, "owned_receipt", null);
        }
        String received(String phone) { return deliveries.remove(phone); }
    }
}
