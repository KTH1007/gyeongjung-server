package com.gyeongjung.schedule.infrastructure;

import com.gyeongjung.schedule.application.Holiday;
import com.gyeongjung.schedule.application.port.out.HolidaySource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

class HolidayApiClient implements HolidaySource {

    // 한 달에 공휴일이 50일을 넘을 수 없어 한 번에 모두 받는다.
    private static final String PATH =
            "/B090041/openapi/service/SpcdeInfoService/getRestDeInfo"
                    + "?serviceKey={key}&solYear={year}&solMonth={month}&numOfRows=50";
    private static final String OK = "00";
    private static final String NO_DOCTYPE = "http://apache.org/xml/features/disallow-doctype-decl";

    private final RestClient restClient;
    private final String key;

    HolidayApiClient(HolidayApiProperties properties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.connectTimeout());
        requestFactory.setReadTimeout(properties.readTimeout());
        this.restClient =
                RestClient.builder()
                        .baseUrl(properties.baseUrl())
                        .requestFactory(requestFactory)
                        .build();
        this.key = properties.key();
    }

    @Override
    public List<Holiday> fetch(YearMonth month) {
        Element response = parse(request(month));
        String code = text(response, "resultCode");
        if (!OK.equals(code)) {
            throw new IllegalStateException("특일 API 오류: 결과 코드 " + code);
        }
        NodeList items = response.getElementsByTagName("item");
        List<Holiday> holidays = new ArrayList<>();
        for (int i = 0; i < items.getLength(); i++) {
            Element item = (Element) items.item(i);
            if ("Y".equals(text(item, "isHoliday"))) {
                holidays.add(toHoliday(item));
            }
        }
        return holidays;
    }

    // 문자열로 받으면 응답에 문자 집합이 없어 한글이 깨진다. 바이트로 받아 XML 선언의 인코딩을 쓰게 한다.
    private byte[] request(YearMonth month) {
        String monthOfYear = "%02d".formatted(month.getMonthValue());
        return restClient
                .get()
                .uri(PATH, key, month.getYear(), monthOfYear)
                .retrieve()
                .body(byte[].class);
    }

    private static Element parse(byte[] body) {
        if (body == null) {
            throw new IllegalStateException("특일 API 응답 본문이 비었다");
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            // 응답 XML이 이 서버의 파일이나 다른 주소를 읽게 하지 못하도록 막는다.
            factory.setFeature(NO_DOCTYPE, true);
            return factory.newDocumentBuilder()
                    .parse(new ByteArrayInputStream(body))
                    .getDocumentElement();
        } catch (ParserConfigurationException | SAXException | IOException e) {
            throw new IllegalStateException("특일 API 응답이 XML이 아니다", e);
        }
    }

    private static Holiday toHoliday(Element item) {
        LocalDate date = LocalDate.parse(text(item, "locdate"), DateTimeFormatter.BASIC_ISO_DATE);
        return new Holiday(date, text(item, "dateName"));
    }

    private static String text(Element parent, String tag) {
        NodeList found = parent.getElementsByTagName(tag);
        if (found.getLength() == 0) {
            throw new IllegalStateException("특일 API 응답에 " + tag + "가 없다");
        }
        return found.item(0).getTextContent();
    }
}
