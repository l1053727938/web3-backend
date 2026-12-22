// SPDX-License-Identifier: MIT
pragma solidity ^0.8.20;

/**
 * @dev 仅用于第 6 周 Day 5-6 归集 gas 实测的最小 ERC-20。
 * 无外部依赖，可直接 forge create 部署到本地 Anvil：
 *   forge create file/solidity/SweepToken.sol:SweepToken \
 *     --rpc-url http://127.0.0.1:8545 \
 *     --private-key <Anvil #0 私钥> --broadcast \
 *     --constructor-args 1000000000000000000000000
 */
contract SweepToken {
    string public name = "Sweep Token";
    string public symbol = "SWT";
    uint8 public decimals = 18;
    uint256 public totalSupply;

    mapping(address => uint256) public balanceOf;
    mapping(address => mapping(address => uint256)) public allowance;

    event Transfer(address indexed from, address indexed to, uint256 value);
    event Approval(address indexed owner, address indexed spender, uint256 value);

    constructor(uint256 initialSupply) {
        totalSupply = initialSupply;
        balanceOf[msg.sender] = initialSupply;
        emit Transfer(address(0), msg.sender, initialSupply);
    }

    function transfer(address to, uint256 value) external returns (bool) {
        require(balanceOf[msg.sender] >= value, "insufficient balance");
        balanceOf[msg.sender] -= value;
        balanceOf[to] += value;
        emit Transfer(msg.sender, to, value);
        return true;
    }

    function approve(address spender, uint256 value) external returns (bool) {
        allowance[msg.sender][spender] = value;
        emit Approval(msg.sender, spender, value);
        return true;
    }

    function transferFrom(address from, address to, uint256 value) external returns (bool) {
        require(balanceOf[from] >= value, "insufficient balance");
        require(allowance[from][msg.sender] >= value, "insufficient allowance");
        allowance[from][msg.sender] -= value;
        balanceOf[from] -= value;
        balanceOf[to] += value;
        emit Transfer(from, to, value);
        return true;
    }
}