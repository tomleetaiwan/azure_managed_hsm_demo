# Azure Key Vault Managed HSM AES-256-GCM 示範

本專案示範如何透過 Azure Key Vault Managed HSM 的 [Azure Key Vault Key client library for Java](https://github.com/Azure/azure-sdk-for-java/blob/main/sdk/keyvault/azure-security-keyvault-keys/README.md)，使用 AES-256-GCM 演算法進行加解密，目前 Azure Key Vault 系例產品線中要到 Managed HSM 等級才提供 AES-256-GCM，其他等級僅提供 AES-256。

## 環境需求

| 項目 | 版本 |
|------|------|
| Java | 21（LTS） |
| Maven | 3.9+ |
| azure-security-keyvault-keys | 4.10.6 |
| azure-identity | 1.18.1 |

## 執行前環境變數設定

```powershell
$env:KEY_VAULT_URL = "https://<your-hsm-name>.managedhsm.azure.net/"

$env:JAVA_HOME = "<path-to-jdk-21>"

# 若開發者同時加入多個 Microsoft Entra ID 租戶，需要指明使用哪一個租用戶，否則 DefaultAzureCredential 可能抓到錯誤的租用戶令牌，若 az login 沒有指定租戶 ID 就必須在環境變數內設定

$env:AZURE_TENANT_ID = "<your-tenant-id>"
```

身份驗證使用 `DefaultAzureCredential`，本機開發建議先執行 `az login`：

```powershell
az login --tenant <your-tenant-id>

az account get-access-token   
```

執行程式：

```powershell
mvn clean compile exec:java
```

---

## Azure Managed HSM 權限設定（Local RBAC）

Managed HSM 使用**獨立的本地 RBAC 系統**，與 Azure 訂閱層級的 Key Vault 權限完全分離，必須在 HSM 資料平面單獨指派。

### 重要：本地角色定義 (Local RBAC)與官方文件的差異

Azure 官方文件對角色的描述是理想情況，**實際每個 HSM 的角色定義可能不同**。建議在指派前先確認角色實際包含的權限：

```powershell
az keyvault role definition list --hsm-name <hsm-name> `
  --query "[].{name:roleName, permissions:permissions[].dataActions}" -o json
```

### 本專案 HSM（kvhsm-tomdemo）的實際角色對應

| 角色 | 實際包含的操作 | 用途 |
|------|--------------|------|
| `Managed HSM Administrator` | 安全網域備份/還原、設定管理 | HSM 維運管理員 |
| `Managed HSM Crypto Officer` | RBAC 管理、角色定義維護 | 安全管理員 |
| **`Managed HSM Crypto User`** | **keys/create、keys/read、keys/encrypt、keys/decrypt 等完整金鑰操作** | **應用程式服務帳號** |
| `Managed HSM Crypto Service Encryption User` | 服務端透明加密（僅 wrap/unwrap） | Azure 服務整合 |

> **本範例程式需要的權限角色是 `Managed HSM Crypto User`** ，以便同時具備 `keys/create` 和 `keys/encrypt`/`keys/decrypt` 能力。

### 指派角色

```powershell
# 取得目前登入使用者的 Object ID
$objectId = az ad signed-in-user show --query "id" -o tsv

# 指派 Managed HSM Crypto User 角色（包含金鑰建立與加解密權限）
az keyvault role assignment create `
  --hsm-name <hsm-name> `
  --role "Managed HSM Crypto User" `
  --assignee $objectId `
  --scope "/"
```

### 確認角色指派

```powershell
az keyvault role assignment list --hsm-name <hsm-name> `
  --scope "/" `
  --query "[].{role:roleName, principal:principalName}" -o table
```


---

## 兩種加解密寫法比較

### 方式一：簡單寫法（無 Additional Authenticated Data）

```java
EncryptResult encrypted = cryptoClient.encrypt(EncryptionAlgorithm.A256GCM, plaintext);

DecryptResult decrypted = cryptoClient.decrypt(
    DecryptParameters.createA256GcmParameters(
        encrypted.getCipherText(),
        encrypted.getIv(),
        encrypted.getAuthenticationTag(),
        null),          // 無 Additional Authenticated Data
    Context.NONE);
```

- 程式碼精簡，只需指定演算法常數即可
- **沒有 Additional Authenticated Data 保護**：僅確保密文完整性，無法防止密文被挪用至其他情境

---

### 方式二：`EncryptParameters` 寫法（含 Additional Authenticated Data）

```java
byte[] additionalAuthenticatedData = "demo-aad".getBytes(StandardCharsets.UTF_8);

EncryptResult encrypted = cryptoClient.encrypt(
    EncryptParameters.createA256GcmParameters(plaintext, additionalAuthenticatedData),
    Context.NONE);

DecryptResult decrypted = cryptoClient.decrypt(
    DecryptParameters.createA256GcmParameters(
        encrypted.getCipherText(),
        encrypted.getIv(),
        encrypted.getAuthenticationTag(),
        additionalAuthenticatedData),   // 解密時必須傳入相同的 Additional Authenticated Data
    Context.NONE);
```

- 程式碼較繁瑣，需額外管理 Additional Authenticated Data 的值
- **有 Additional Authenticated Data 保護**：密文被綁定至特定情境，安全性更高

---

## 什麼是 Additional Authenticated Data？

Additional Authenticated Data 是 GCM 模式（Galois/Counter Mode）提供的**情境綁定**機制。

### 運作原理

AES-GCM 在加密時，除了對明文加密之外，還會把 Additional Authenticated Data 納入 GHASH 計算，產生一組**認證標籤（Authentication Tag）**。解密時，服務會重新計算這個標籤，若 Additional Authenticated Data 不符則認證失敗，解密直接拒絕。

重要的是，**Additional Authenticated Data 本身不會被加密**，也不會傳輸到服務（它只影響認證標籤的計算）。

```
加密：GHASH(Additional Authenticated Data, 密文) → 認證標籤
解密：GHASH(Additional Authenticated Data', 密文) → 認證標籤'  →  若標籤不符則失敗
```

### Additional Authenticated Data 能防範什麼？

| 攻擊情境 | 無 Additional Authenticated Data | 有 Additional Authenticated Data |
|----------|----------------------------------|----------------------------------|
| 攻擊者把 A 使用者的密文拿來當 B 使用者的資料解密 | ✅ 成功解密（無法察覺） | ❌ 認證標籤驗證失敗 |
| 把「付款金額」欄位的密文換到「收款帳號」欄位 | ✅ 成功解密 | ❌ 認證標籤驗證失敗 |
| 竄改密文內容 | ❌ 認證標籤驗證失敗 | ❌ 認證標籤驗證失敗 |

### 何時需要 Additional Authenticated Data？

**不需要 Additional Authenticated Data**（使用方式一）：
- 加密的資料只有單一用途，情境混淆的風險極低
- 快速原型或概念驗證

**建議使用 Additional Authenticated Data**（使用方式二）：
- 加密多筆不同性質的資料（例如不同欄位、不同使用者）
- 資料庫欄位加密（可將資料表名稱 + 欄位名稱 + 主鍵作為 Additional Authenticated Data）
- 多租戶系統（可將租戶 ID 作為 Additional Authenticated Data，防止跨租戶密文混用）

### Additional Authenticated Data 設計範例

```java
// 資料庫欄位加密：用 "資料表名稱:欄位名稱:主鍵" 作為 Additional Authenticated Data
String contextString = "users:email:12345";
byte[] additionalAuthenticatedData = contextString.getBytes(StandardCharsets.UTF_8);

// 多租戶：用租戶 ID 作為 Additional Authenticated Data
byte[] additionalAuthenticatedData = tenantId.getBytes(StandardCharsets.UTF_8);

// 金融交易：用 "交易ID:付款帳號:收款帳號:金額" 作為 Additional Authenticated Data
// 確保攻擊者無法把 A 筆交易的加密金額移花接木到 B 筆交易
String transactionContext = String.format("txn:%s:from:%s:to:%s:amount:%s",
    transactionId, senderAccountId, receiverAccountId, amount);
byte[] additionalAuthenticatedData = transactionContext.getBytes(StandardCharsets.UTF_8);
```

> **注意**：Additional Authenticated Data 必須在加解密兩端保持一致，且應妥善儲存（通常可明文存放，因為它不需要保密，只需要正確）。
