package com.flightpricemonitor.app.crawl;

import com.flightpricemonitor.app.util.TripType;

/** 平台解析出的单条航班报价。 */
public class Offer {
    public double price;
    public String airline = "";
    public String flightNo = "";
    public String departTime = "";
    public String arriveTime = "";
    public String cabin = "";
    /** 直飞 / 中转N次；空=未知。 */
    public String tripType = "";
    /** 中转机场名，多个用 / 分隔，如 西安咸阳/成都双流。 */
    public String transferAirports = "";
    /** 出门到落地总分钟（含中转等待）。 */
    public int durationMin = 0;
    /** 中转等待合计分钟。 */
    public int layoverMin = 0;
    /** 各航段飞行分钟，用 / 分隔，如 150/200（不含中转等待）。 */
    public String legDurations = "";

    public Offer() {
    }

    public Offer(double price) {
        this.price = price;
    }

    public boolean valid() {
        return price >= 100 && price <= 50000;
    }

    public String key() {
        return flightNo + "|" + departTime + "|" + price + "|" + tripType;
    }

    /** 若尚未标注，则按航班号尝试推断中转。 */
    public void fillTripTypeIfEmpty() {
        if (tripType != null && !tripType.isEmpty()) {
            return;
        }
        tripType = TripType.inferFromFlightNo(flightNo);
    }
}
