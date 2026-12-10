use chrono::NaiveDate;

use crate::cn_work_calendar::is_workday;

fn date(value: &str) -> NaiveDate {
    NaiveDate::parse_from_str(value, "%Y-%m-%d").expect("测试日期应有效")
}

#[test]
fn explicit_makeup_workdays_override_weekends() {
    for value in [
        "2024-02-04",
        "2025-02-08",
        "2026-02-14",
        "2026-10-10",
        "2027-01-31",
        "2027-10-09",
    ] {
        assert_eq!(is_workday(date(value)), Some(true), "{value}");
    }
}

#[test]
fn holidays_and_ordinary_weekends_are_off() {
    for value in [
        "2024-02-12",
        "2025-10-01",
        "2026-02-17",
        "2027-02-08",
        "2027-03-06",
        "2027-03-07",
    ] {
        assert_eq!(is_workday(date(value)), Some(false), "{value}");
    }
}

#[test]
fn spring_festival_boundaries_are_explicit() {
    assert_eq!(is_workday(date("2025-01-27")), Some(true));
    assert_eq!(is_workday(date("2025-02-05")), Some(true));
    assert_eq!(is_workday(date("2026-02-14")), Some(true));
    assert_eq!(is_workday(date("2026-02-24")), Some(true));
    assert_eq!(is_workday(date("2027-02-04")), Some(true));
    assert_eq!(is_workday(date("2027-02-14")), Some(true));
}

#[test]
fn year_boundaries_do_not_leak_between_years() {
    assert_eq!(is_workday(date("2024-12-31")), Some(true));
    assert_eq!(is_workday(date("2025-01-01")), Some(false));
    assert_eq!(is_workday(date("2025-12-31")), Some(true));
    assert_eq!(is_workday(date("2026-01-01")), Some(false));
    assert_eq!(is_workday(date("2026-12-31")), Some(true));
    assert_eq!(is_workday(date("2027-01-01")), Some(false));
    assert_eq!(is_workday(date("2027-12-31")), Some(true));
}

#[test]
fn unknown_years_return_none() {
    assert_eq!(is_workday(date("2023-12-31")), None);
    assert_eq!(is_workday(date("2028-01-01")), None);
    assert_eq!(is_workday(date("2099-01-01")), None);
}
