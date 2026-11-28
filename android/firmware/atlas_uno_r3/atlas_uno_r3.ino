/*
 * Atlas Pocket Field Probe Firmware v2.0.0 — Arduino Uno R3 (ATmega328P + ATmega16U2)
 * USB-C OTG Hardware Extension for Google Pixel 10 Pro XL (Atlas App)
 * Protocol: 115200 baud, 8N1, newline-delimited ASCII commands -> structured single-line replies.
 *
 * v1.0 Commands:
 *   PING | INFO | ADC | SCOPE <ch> | DIG | PIN <2..13> <IN|PU|HI|LO>
 *   PWM <3|5|6|9|10|11> <0..255> | TONE <pin> <hz> | FREQ | I2C | BLINK <n>
 *
 * v2.0 Commands (7 Zero-Extra-Parts Hardware Upgrades):
 *   1. LOGIC <trig 0=NOW|1=RISE|2=FALL> <pin 2..7> <delay_us 0..100> -> 6-ch PIND logic analyzer (256 frames)
 *   2. TSCOPE <ch 0..5>        -> Turbo ~55 kS/s 256-sample 8-bit scope burst (for Pixel ARMv9 FFT!)
 *   3. CABLE                   -> 8-wire D2..D9 continuity, crossover & short-circuit mapper
 *   4. BAUD                    -> D2 UART pulse-width baud-rate auto-detector
 *   5. EEWRITE <hex> / EEREAD / EEWIPE -> 1 KB non-volatile EEPROM vault (paired w/ Pixel Titan M2 AES-GCM)
 *   6. SPIID                   -> Hardware SPI (D10-D13) JEDEC 0x9F Flash ID prober
 *   7. ALERT <0|1|2|3>         -> Physical Geiger click / alarm chime / beacon on D13 + D9
 */

#include <Arduino.h>
#include <Wire.h>
#include <SPI.h>
#include <EEPROM.h>

static char cmdBuf[256];
static uint16_t cmdLen = 0;

// Shared 256-byte high-speed capture buffer (reused by LOGIC and TSCOPE to keep SRAM < 950B!)
static uint8_t sharedBuf[256];

static void printHexByte(uint8_t b) {
  if (b < 0x10) Serial.print('0');
  Serial.print(b, HEX);
}

static int hexVal(char c) {
  if (c >= '0' && c <= '9') return c - '0';
  if (c >= 'A' && c <= 'F') return c - 'A' + 10;
  if (c >= 'a' && c <= 'f') return c - 'a' + 10;
  return -1;
}

static uint16_t readVccMillivolts() {
  uint8_t oldAdmux = ADMUX;
  ADMUX = _BV(REFS0) | _BV(MUX3) | _BV(MUX2) | _BV(MUX1);
  delay(2);
  ADCSRA |= _BV(ADSC);
  while (bit_is_set(ADCSRA, ADSC)) {}
  uint16_t raw = ADC;
  ADMUX = oldAdmux;
  if (raw == 0) return 5000;
  return (uint16_t)(1125300UL / raw);
}

static float readInternalTempC() {
  uint8_t oldAdmux = ADMUX;
  ADMUX = _BV(REFS1) | _BV(REFS0) | _BV(MUX3);
  delay(5);
  ADCSRA |= _BV(ADSC);
  while (bit_is_set(ADCSRA, ADSC)) {}
  (void)ADC;
  ADCSRA |= _BV(ADSC);
  while (bit_is_set(ADCSRA, ADSC)) {}
  uint16_t raw = ADC;
  ADMUX = oldAdmux;
  delay(2);
  return ((float)raw - 324.31f) / 1.22f;
}

static void handleInfo() {
  uint16_t vcc = readVccMillivolts();
  float tempC = readInternalTempC();
  Serial.print(F("INFO board=UNO_R3 mcu=ATmega328P fw=2.0.0 vcc_mv="));
  Serial.print(vcc);
  Serial.print(F(" temp_c="));
  Serial.print(tempC, 1);
  Serial.print(F(" uptime_ms="));
  Serial.println(millis());
}

static void handleAdc() {
  uint16_t vcc = readVccMillivolts();
  Serial.print(F("ADC vcc_mv="));
  Serial.print(vcc);
  for (uint8_t ch = 0; ch < 6; ch++) {
    (void)analogRead(A0 + ch);
    uint16_t raw = analogRead(A0 + ch);
    uint32_t mv = ((uint32_t)raw * vcc) / 1023UL;
    Serial.print(F(" A"));
    Serial.print(ch);
    Serial.print('=');
    Serial.print(mv);
  }
  Serial.println();
}

static void handleScope(int ch) {
  if (ch < 0 || ch > 5) ch = 0;
  uint16_t vcc = readVccMillivolts();
  uint16_t samples[64];
  (void)analogRead(A0 + ch);
  unsigned long t0 = micros();
  for (uint8_t i = 0; i < 64; i++) {
    samples[i] = analogRead(A0 + ch);
  }
  unsigned long dtUs = (micros() - t0) / 64UL;
  Serial.print(F("SCOPE ch="));
  Serial.print(ch);
  Serial.print(F(" dt_us="));
  Serial.print(dtUs);
  Serial.print(F(" vcc_mv="));
  Serial.print(vcc);
  Serial.print(F(" samples="));
  for (uint8_t i = 0; i < 64; i++) {
    if (i > 0) Serial.print(',');
    Serial.print(samples[i]);
  }
  Serial.println();
}

// 2. Turbo ~55 kS/s 256-sample 8-bit Scope Burst (prescaler /16, ADLAR left-adjusted)
static void handleTurboScope(int ch) {
  if (ch < 0 || ch > 5) ch = 0;
  uint16_t vcc = readVccMillivolts();
  uint8_t oldAdcsra = ADCSRA;
  uint8_t oldAdmux = ADMUX;

  // AVcc ref + ADLAR (8-bit result in ADCH) + channel 0..5
  ADMUX = _BV(REFS0) | _BV(ADLAR) | (ch & 0x07);
  // Prescaler = 16 (ADPS2=1, ADPS1=0, ADPS0=0) -> 1 MHz ADC clock (~55-65 kS/s!)
  ADCSRA = _BV(ADEN) | _BV(ADPS2);
  // Dummy conversion to settle mux
  ADCSRA |= _BV(ADSC);
  while (bit_is_set(ADCSRA, ADSC)) {}
  (void)ADCH;

  unsigned long t0 = micros();
  for (uint16_t i = 0; i < 256; i++) {
    ADCSRA |= _BV(ADSC);
    while (bit_is_set(ADCSRA, ADSC)) {}
    sharedBuf[i] = ADCH;
  }
  unsigned long elapsedUs = micros() - t0;

  // Restore standard Arduino ADC registers cleanly
  ADMUX = oldAdmux;
  ADCSRA = oldAdcsra;

  uint32_t srHz = (elapsedUs > 0) ? (256000000UL / elapsedUs) : 50000UL;
  Serial.print(F("TSCOPE ch="));
  Serial.print(ch);
  Serial.print(F(" sr_hz="));
  Serial.print(srHz);
  Serial.print(F(" vcc_mv="));
  Serial.print(vcc);
  Serial.print(F(" count=256 hex="));
  for (uint16_t i = 0; i < 256; i++) {
    printHexByte(sharedBuf[i]);
  }
  Serial.println();
}

// 1. 6-Channel High-Speed Logic Analyzer (D2..D7 direct Port-D PIND register capture)
static void handleLogic(int trigMode, int trigPin, int delayUs) {
  if (trigPin < 2 || trigPin > 7) trigPin = 2;
  if (delayUs < 0) delayUs = 0;
  if (delayUs > 100) delayUs = 100;
  for (uint8_t p = 2; p <= 7; p++) pinMode(p, INPUT);

  uint8_t bitMask = (1U << trigPin);
  uint8_t triggered = 1;
  if (trigMode == 1 || trigMode == 2) {
    triggered = 0;
    unsigned long deadline = millis() + 1200UL;
    uint8_t prev = (PIND & bitMask);
    while (millis() < deadline) {
      uint8_t cur = (PIND & bitMask);
      if (trigMode == 1 && !prev && cur) { triggered = 1; break; }
      if (trigMode == 2 && prev && !cur) { triggered = 1; break; }
      prev = cur;
    }
  }

  unsigned long t0 = micros();
  if (delayUs == 0) {
    noInterrupts();
    for (uint16_t i = 0; i < 256; i++) {
      sharedBuf[i] = (PIND >> 2) & 0x3F;
      __asm__ __volatile__("nop\n\tnop\n\tnop\n\tnop\n\t");
    }
    interrupts();
  } else {
    for (uint16_t i = 0; i < 256; i++) {
      sharedBuf[i] = (PIND >> 2) & 0x3F;
      delayMicroseconds((unsigned int)delayUs);
    }
  }
  unsigned long elapsedUs = micros() - t0;
  uint32_t dtNs = (uint32_t)((elapsedUs * 1000UL) / 256UL);

  Serial.print(F("LOGIC trig="));
  Serial.print(triggered);
  Serial.print(F(" dt_ns="));
  Serial.print(dtNs);
  Serial.print(F(" count=256 hex="));
  for (uint16_t i = 0; i < 256; i++) {
    printHexByte(sharedBuf[i]);
  }
  Serial.println();
}

// 3. 8-Wire Cable Continuity & Short-Circuit Mapper (D2..D9)
static void handleCable() {
  for (uint8_t p = 2; p <= 9; p++) pinMode(p, INPUT_PULLUP);
  delay(2);
  uint8_t gndMask = 0;
  for (uint8_t p = 2; p <= 9; p++) {
    if (digitalRead(p) == LOW) gndMask |= (1U << (p - 2));
  }

  Serial.print(F("CABLE gnd="));
  if (gndMask == 0) {
    Serial.print(F("NONE"));
  } else {
    bool first = true;
    for (uint8_t p = 2; p <= 9; p++) {
      if (gndMask & (1U << (p - 2))) {
        if (!first) Serial.print(',');
        Serial.print('D');
        Serial.print(p);
        first = false;
      }
    }
  }

  Serial.print(F(" pairs="));
  bool anyPair = false;
  for (uint8_t p = 2; p <= 9; p++) {
    if (gndMask & (1U << (p - 2))) continue;
    pinMode(p, OUTPUT);
    digitalWrite(p, LOW);
    delayMicroseconds(150);
    for (uint8_t q = p + 1; q <= 9; q++) {
      if (gndMask & (1U << (q - 2))) continue;
      if (digitalRead(q) == LOW) {
        if (anyPair) Serial.print(',');
        Serial.print('D');
        Serial.print(p);
        Serial.print(F("-D"));
        Serial.print(q);
        anyPair = true;
      }
    }
    pinMode(p, INPUT_PULLUP);
  }
  if (!anyPair) Serial.print(F("OPEN"));
  Serial.println();
  for (uint8_t p = 2; p <= 9; p++) pinMode(p, INPUT);
}

// 4. UART Baud-Rate Auto-Detector on D2
static void handleBaud() {
  pinMode(2, INPUT_PULLUP);
  unsigned long minUs = 999999UL;
  uint8_t count = 0;
  unsigned long deadline = millis() + 600UL;
  while (millis() < deadline && count < 32) {
    unsigned long wLow = pulseIn(2, LOW, 60000UL);
    if (wLow >= 6 && wLow < 20000UL) {
      if (wLow < minUs) minUs = wLow;
      count++;
    }
    unsigned long wHigh = pulseIn(2, HIGH, 60000UL);
    if (wHigh >= 6 && wHigh < 20000UL) {
      if (wHigh < minUs) minUs = wHigh;
      count++;
    }
  }
  long estBaud = 0;
  if (count > 0 && minUs < 999999UL) {
    long raw = 1000000L / (long)minUs;
    const long stdRates[] = {1200, 2400, 4800, 9600, 19200, 38400, 57600, 115200};
    long bestDiff = 999999L;
    for (uint8_t i = 0; i < 8; i++) {
      long d = labs(raw - stdRates[i]);
      if (d < bestDiff) { bestDiff = d; estBaud = stdRates[i]; }
    }
  }
  Serial.print(F("BAUD pin=D2 pulses="));
  Serial.print(count);
  Serial.print(F(" min_us="));
  Serial.print(count > 0 ? minUs : 0UL);
  Serial.print(F(" est="));
  Serial.println(estBaud);
}

// 5. 1 KB Hardware EEPROM Encrypted Dead-Drop (Magic 0xA7 0x5A + 2-byte length + data)
static void handleEeWrite(const char* hexStr) {
  if (!hexStr) { Serial.println(F("ERR EEWRITE missing hex")); return; }
  size_t len = strlen(hexStr);
  if (len < 2 || (len % 2) != 0 || (len / 2) > 480) {
    Serial.println(F("ERR EEWRITE hex must be even 2..960 chars"));
    return;
  }
  uint16_t byteLen = (uint16_t)(len / 2);
  EEPROM.update(0, 0xA7);
  EEPROM.update(1, 0x5A);
  EEPROM.update(2, (uint8_t)(byteLen >> 8));
  EEPROM.update(3, (uint8_t)(byteLen & 0xFF));
  for (uint16_t i = 0; i < byteLen; i++) {
    int hi = hexVal(hexStr[i * 2]);
    int lo = hexVal(hexStr[i * 2 + 1]);
    if (hi < 0 || lo < 0) { Serial.println(F("ERR EEWRITE bad hex")); return; }
    EEPROM.update(4 + i, (uint8_t)((hi << 4) | lo));
  }
  Serial.print(F("OK EEWRITE bytes="));
  Serial.println(byteLen);
}

static void handleEeRead() {
  if (EEPROM.read(0) != 0xA7 || EEPROM.read(1) != 0x5A) {
    Serial.println(F("EEREAD empty=1 bytes=0 hex=NONE"));
    return;
  }
  uint16_t byteLen = ((uint16_t)EEPROM.read(2) << 8) | EEPROM.read(3);
  if (byteLen == 0 || byteLen > 480) {
    Serial.println(F("EEREAD empty=1 bytes=0 hex=NONE"));
    return;
  }
  Serial.print(F("EEREAD empty=0 bytes="));
  Serial.print(byteLen);
  Serial.print(F(" hex="));
  for (uint16_t i = 0; i < byteLen; i++) {
    printHexByte(EEPROM.read(4 + i));
  }
  Serial.println();
}

static void handleEeWipe() {
  for (uint16_t i = 0; i < 484; i++) EEPROM.update(i, 0xFF);
  Serial.println(F("OK EEWIPE cleared=484"));
}

// 6. Hardware SPI JEDEC 0x9F Flash ID Prober (D10=CS, D11=MOSI, D12=MISO, D13=SCK)
static void handleSpiId() {
  pinMode(10, OUTPUT);
  digitalWrite(10, HIGH);
  SPI.begin();
  SPI.beginTransaction(SPISettings(1000000, MSBFIRST, SPI_MODE0));
  digitalWrite(10, LOW);
  delayMicroseconds(10);
  SPI.transfer(0x9F);
  uint8_t mfg = SPI.transfer(0x00);
  uint8_t memType = SPI.transfer(0x00);
  uint8_t cap = SPI.transfer(0x00);
  digitalWrite(10, HIGH);
  SPI.endTransaction();
  SPI.end();

  Serial.print(F("SPIID mfg=0x")); printHexByte(mfg);
  Serial.print(F(" type=0x")); printHexByte(memType);
  Serial.print(F(" cap=0x")); printHexByte(cap);
  Serial.println();
}

// 7. Physical Alert / Geiger Clicker Bridge (D13 LED + D9 Buzzer/Output)
static void handleAlert(int mode) {
  pinMode(LED_BUILTIN, OUTPUT);
  if (mode == 1) { // Geiger click
    digitalWrite(LED_BUILTIN, HIGH);
    tone(9, 2800, 18);
    delay(20);
    digitalWrite(LED_BUILTIN, LOW);
    Serial.println(F("OK ALERT CLICK"));
  } else if (mode == 2) { // Security alarm chirp
    for (int i = 0; i < 3; i++) {
      digitalWrite(LED_BUILTIN, HIGH);
      tone(9, 2400, 90);
      delay(110);
      digitalWrite(LED_BUILTIN, LOW);
      tone(9, 1700, 90);
      delay(110);
    }
    noTone(9);
    Serial.println(F("OK ALERT SIREN"));
  } else if (mode == 3) { // Slow beacon pulse
    digitalWrite(LED_BUILTIN, HIGH);
    delay(220);
    digitalWrite(LED_BUILTIN, LOW);
    Serial.println(F("OK ALERT BEACON"));
  } else {
    noTone(9);
    digitalWrite(LED_BUILTIN, LOW);
    Serial.println(F("OK ALERT OFF"));
  }
}

static void handleDig() {
  uint16_t mask = 0;
  for (uint8_t p = 2; p <= 13; p++) {
    if (digitalRead(p) == HIGH) mask |= (1U << p);
  }
  Serial.print(F("DIG mask=0x"));
  Serial.print(mask, HEX);
  for (uint8_t p = 2; p <= 13; p++) {
    Serial.print(F(" D"));
    Serial.print(p);
    Serial.print('=');
    Serial.print(digitalRead(p) == HIGH ? 1 : 0);
  }
  Serial.println();
}

static void handlePin(int pin, const char* mode) {
  if (pin < 2 || pin > 13 || mode == nullptr) {
    Serial.println(F("ERR PIN usage: PIN <2..13> <IN|PU|HI|LO>"));
    return;
  }
  noTone(pin);
  if (strcmp(mode, "IN") == 0) pinMode(pin, INPUT);
  else if (strcmp(mode, "PU") == 0) pinMode(pin, INPUT_PULLUP);
  else if (strcmp(mode, "HI") == 0) { pinMode(pin, OUTPUT); digitalWrite(pin, HIGH); }
  else if (strcmp(mode, "LO") == 0) { pinMode(pin, OUTPUT); digitalWrite(pin, LOW); }
  else { Serial.println(F("ERR PIN mode")); return; }
  Serial.print(F("OK PIN D")); Serial.print(pin); Serial.print(' '); Serial.println(mode);
}

static void handlePwm(int pin, int duty) {
  bool validPwm = (pin == 3 || pin == 5 || pin == 6 || pin == 9 || pin == 10 || pin == 11);
  if (!validPwm || duty < 0 || duty > 255) { Serial.println(F("ERR PWM")); return; }
  pinMode(pin, OUTPUT);
  analogWrite(pin, duty);
  Serial.print(F("OK PWM D")); Serial.print(pin); Serial.print(' '); Serial.println(duty);
}

static void handleTone(int pin, long hz) {
  if (pin < 2 || pin > 13) { Serial.println(F("ERR TONE")); return; }
  if (hz <= 0) {
    noTone(pin);
    Serial.print(F("OK TONE D")); Serial.print(pin); Serial.println(F(" OFF"));
  } else {
    if (hz < 31) hz = 31;
    if (hz > 65000) hz = 65000;
    tone(pin, (unsigned int)hz);
    Serial.print(F("OK TONE D")); Serial.print(pin); Serial.print(' '); Serial.println(hz);
  }
}

static void handleFreq() {
  pinMode(8, INPUT);
  unsigned long highUs = pulseIn(8, HIGH, 250000UL);
  unsigned long lowUs = pulseIn(8, LOW, 250000UL);
  unsigned long period = highUs + lowUs;
  float hz = (period > 0 && highUs > 0 && lowUs > 0) ? (1000000.0f / (float)period) : 0.0f;
  float duty = (period > 0 && highUs > 0 && lowUs > 0) ? (100.0f * (float)highUs / (float)period) : 0.0f;
  Serial.print(F("FREQ pin=D8 hz=")); Serial.print(hz, 1);
  Serial.print(F(" high_us=")); Serial.print(highUs);
  Serial.print(F(" low_us=")); Serial.print(lowUs);
  Serial.print(F(" duty=")); Serial.println(duty, 1);
}

static void handleI2c() {
  Wire.begin();
  Wire.setWireTimeout(3000, true);
  uint8_t found[32];
  uint8_t count = 0;
  for (uint8_t addr = 0x08; addr <= 0x77; addr++) {
    Wire.beginTransmission(addr);
    if (Wire.endTransmission() == 0 && count < 32) found[count++] = addr;
  }
  Wire.end();
  Serial.print(F("I2C count=")); Serial.print(count); Serial.print(F(" addrs="));
  if (count == 0) Serial.println(F("NONE"));
  else {
    for (uint8_t i = 0; i < count; i++) {
      if (i > 0) Serial.print(',');
      Serial.print(F("0x")); printHexByte(found[i]);
    }
    Serial.println();
  }
}

static void handleBlink(int times) {
  if (times < 1) times = 1;
  if (times > 10) times = 10;
  pinMode(LED_BUILTIN, OUTPUT);
  for (int i = 0; i < times; i++) {
    digitalWrite(LED_BUILTIN, HIGH); delay(80);
    digitalWrite(LED_BUILTIN, LOW); delay(80);
  }
  Serial.print(F("OK BLINK ")); Serial.println(times);
}

static void dispatchCommand(char* line) {
  while (*line == ' ' || *line == '\t') line++;
  if (*line == '\0') return;
  char* tok0 = strtok(line, " \t");
  if (!tok0) return;
  for (char* p = tok0; *p; p++) *p = toupper(*p);

  if (strcmp(tok0, "PING") == 0) Serial.println(F("PONG ATLAS-UNO-R3 v2.0"));
  else if (strcmp(tok0, "INFO") == 0) handleInfo();
  else if (strcmp(tok0, "ADC") == 0) handleAdc();
  else if (strcmp(tok0, "SCOPE") == 0) { char* a1 = strtok(nullptr, " \t"); handleScope(a1 ? atoi(a1) : 0); }
  else if (strcmp(tok0, "TSCOPE") == 0) { char* a1 = strtok(nullptr, " \t"); handleTurboScope(a1 ? atoi(a1) : 0); }
  else if (strcmp(tok0, "LOGIC") == 0) {
    char* a1 = strtok(nullptr, " \t");
    char* a2 = strtok(nullptr, " \t");
    char* a3 = strtok(nullptr, " \t");
    handleLogic(a1 ? atoi(a1) : 0, a2 ? atoi(a2) : 2, a3 ? atoi(a3) : 0);
  }
  else if (strcmp(tok0, "CABLE") == 0) handleCable();
  else if (strcmp(tok0, "BAUD") == 0) handleBaud();
  else if (strcmp(tok0, "EEWRITE") == 0) { char* a1 = strtok(nullptr, " \t"); handleEeWrite(a1); }
  else if (strcmp(tok0, "EEREAD") == 0) handleEeRead();
  else if (strcmp(tok0, "EEWIPE") == 0) handleEeWipe();
  else if (strcmp(tok0, "SPIID") == 0) handleSpiId();
  else if (strcmp(tok0, "ALERT") == 0) { char* a1 = strtok(nullptr, " \t"); handleAlert(a1 ? atoi(a1) : 1); }
  else if (strcmp(tok0, "DIG") == 0) handleDig();
  else if (strcmp(tok0, "PIN") == 0) {
    char* a1 = strtok(nullptr, " \t");
    char* a2 = strtok(nullptr, " \t");
    if (a2) for (char* p = a2; *p; p++) *p = toupper(*p);
    handlePin(a1 ? atoi(a1) : -1, a2);
  }
  else if (strcmp(tok0, "PWM") == 0) {
    char* a1 = strtok(nullptr, " \t");
    char* a2 = strtok(nullptr, " \t");
    handlePwm(a1 ? atoi(a1) : -1, a2 ? atoi(a2) : -1);
  }
  else if (strcmp(tok0, "TONE") == 0) {
    char* a1 = strtok(nullptr, " \t");
    char* a2 = strtok(nullptr, " \t");
    handleTone(a1 ? atoi(a1) : -1, a2 ? atol(a2) : 0);
  }
  else if (strcmp(tok0, "FREQ") == 0) handleFreq();
  else if (strcmp(tok0, "I2C") == 0) handleI2c();
  else if (strcmp(tok0, "BLINK") == 0) { char* a1 = strtok(nullptr, " \t"); handleBlink(a1 ? atoi(a1) : 3); }
  else { Serial.print(F("ERR UNKNOWN ")); Serial.println(tok0); }
}

void setup() {
  pinMode(LED_BUILTIN, OUTPUT);
  digitalWrite(LED_BUILTIN, LOW);
  Serial.begin(115200);
  delay(50);
  Serial.println(F("READY ATLAS-UNO-R3 v2.0"));
}

void loop() {
  while (Serial.available() > 0) {
    char c = (char)Serial.read();
    if (c == '\r' || c == '\n') {
      if (cmdLen > 0) {
        cmdBuf[cmdLen] = '\0';
        dispatchCommand(cmdBuf);
        cmdLen = 0;
      }
    } else if (cmdLen < sizeof(cmdBuf) - 1) {
      cmdBuf[cmdLen++] = c;
    }
  }
}
